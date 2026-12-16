package com.opensolr.notes.index

import android.content.Context
import com.opensolr.notes.data.AppPrefs
import com.opensolr.notes.data.NotesDb
import com.opensolr.notes.net.IndexConnection
import com.opensolr.notes.net.IndexMissingException
import com.opensolr.notes.net.OpensolrApi
import com.opensolr.notes.net.ServiceException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The notes index of this phone, as Opensolr Photos and Mail have theirs: notes_<device id>__dense, or one
 * made by another phone of the account that the reader chose to share. Made with the platform's web crawler
 * configuration, which is what the hosted search page at search.opensolr.com/<index> expects.
 */
class NotesIndex(context: Context) {

    private val prefs = AppPrefs(context)
    private val api = OpensolrApi(prefs)
    private val db = NotesDb(context)

    /** notes_<device id>__dense: the index this phone makes for itself. */
    val ownName: String get() = "notes_" + prefs.installId + "__dense"

    /** The index this phone writes to: the account's notes index once resolved, else its own. */
    val name: String get() = prefs.chosenIndex ?: ownName

    suspend fun ensure(): IndexConnection = lock.withLock {
        val who = prefs.email
        prefs.chosenIndex?.let { chosen ->
            IndexConnection.fromJson(prefs.connectionJson)?.takeIf { it.indexName == chosen && verified == chosen }?.let { return@withLock it }
        }
        val all = api.indexNames()
        // One notes index per Opensolr account: an index already on the account is taken as it is, whichever
        // phone made it, so every phone of the account sees the same notes. Only an account without one gets a new index.
        val name = all.filter { NOTES.matches(it) }.minOrNull() ?: ownName
        val exists = all.contains(name)
        if (!exists) {
            prefs.connectionJson = ""
            api.createIndex(name, region())
        }
        val connection = connectionWithRetry(name)
        if (prefs.email != who) throw ServiceException("Signed out")
        // A new or different index holds none of the notes synced before: they go up again instead of being dropped as gone
        if (!exists || prefs.indexName != name) db.markAllUnsynced()
        prefs.indexName = name
        prefs.chosenIndex = name
        prefs.connectionJson = connection.toJson()
        verified = name
        connection
    }

    /**
     * The index on the current notes config set, checked once per start of the app: one read of its version, and when
     * it is older, notes_config on Opensolr keeps the notes, changes the config set and writes the notes back.
     */
    suspend fun ensureConfig(connection: IndexConnection) {
        if (configured == connection.indexName) return
        // checked on an earlier start of the app for this index and this config: not read again
        val mark = connection.indexName + "|" + CONFIG_VERSION
        if (markStale) { prefs.configuredMark = null; markStale = false }
        if (prefs.configuredMark == mark) { configured = connection.indexName; return }
        var version = SolrClient(connection).configVersion()
        if (version < CONFIG_VERSION) version = api.notesConfig(connection.indexName)
        if (version < CONFIG_VERSION) throw ServiceException("The notes index could not be brought to the current configuration")
        configured = connection.indexName
        prefs.configuredMark = mark
    }

    fun forget() {
        verified = null
        prefs.connectionJson = ""
    }

    /** The region the platform flags as nearest, else the first one new enough. */
    private suspend fun region(): String {
        val regions = api.vectorRegions()
        if (regions.isEmpty()) throw ServiceException("No region can hold this index")
        regions.firstOrNull { it.nearest }?.let { return it.environment }
        return (regions.firstOrNull { versionAtLeast(it.solrVersion, OpensolrApi.MIN_SOLR) } ?: regions.first()).environment
    }

    private fun versionAtLeast(version: String, min: String): Boolean {
        val have = version.split('.').map { it.toIntOrNull() ?: 0 }
        val need = min.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(have.size, need.size)) {
            val h = have.getOrElse(i) { 0 }
            val n = need.getOrElse(i) { 0 }
            if (h != n) return h > n
        }
        return true
    }

    private suspend fun connectionWithRetry(name: String): IndexConnection {
        var last: Exception? = null
        repeat(6) { attempt ->
            try {
                return api.connection(name)
            } catch (e: IndexMissingException) {
                last = e
            } catch (e: ServiceException) {
                last = e
            }
            delay(2000L * (attempt + 1))
        }
        throw last ?: ServiceException("The index is not reachable")
    }

    companion object {
        private val NOTES = Regex("^notes_[a-z0-9-]{1,64}__dense$")

        private val lock = Mutex()

        @Volatile
        private var verified: String? = null

        /** A sync was answered for this index, with its connection: it is there and it is the account's, so a search need not ask again. */
        fun answered(name: String) { verified = name }

        /** The index is read again from Opensolr at the next use: its Search Tuning may have changed. */
        fun refresh() { verified = null; configured = null; markStale = true }
        /** Set by [refresh]: the kept mark no longer counts until the index is checked again. */
        @Volatile var markStale = false

        /** The config set every notes index runs; raise it with Api_lib::NOTES_CONFIG_VERSION and the server's config set. */
        const val CONFIG_VERSION = 1

        /** The index found running the current config set in this process. */
        @Volatile
        private var configured: String? = null
    }
}
