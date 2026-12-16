package com.opensolr.notes.index

import android.content.Context
import com.opensolr.notes.data.AppPrefs
import com.opensolr.notes.data.NotesDb
import com.opensolr.notes.net.IndexConnection
import com.opensolr.notes.net.IndexMissingException
import com.opensolr.notes.net.OpensolrApi
import com.opensolr.notes.net.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Keeps the index in step with the notes on this phone, through ONE call to notes_sync on Opensolr: the unsent notes go
 * up, the notes other phones wrote since the last sync come down, and the ids of the index only when a note was deleted
 * elsewhere. A save or delete runs the same call; the app opened, pull to refresh and Sync now run it too.
 */
class NoteSync(private val context: Context) {

    private val prefs = AppPrefs(context)
    private val api = OpensolrApi(prefs)
    private val db = NotesDb(context)
    private val index = NotesIndex(context)

    /** The full sync: the index made or checked once, then one notes_sync call (more only for a first sync of a big index). */
    suspend fun run(): String? = lock.withLock {
        if (!prefs.signedIn) return@withLock null
        val known = IndexConnection.fromJson(prefs.connectionJson)?.takeIf { it.indexName == index.name && it.indexName == prefs.indexName }
        val connection = known ?: index.ensure()
        linked = null
        try {
            index.ensureConfig(connection)
            sync(connection.indexName, links = true).also { if (it == null) prunePics() }
        } catch (e: IndexMissingException) {
            // the index went away or changed owner: made or chosen again, then synced once more
            NotesIndex.refresh()
            prefs.connectionJson = ""
            val again = index.ensure()
            index.ensureConfig(again)
            sync(again.indexName)
        }
    }

    /** The pictures no note shows any more go: looked for when a sync changed something since the last time, else once a day. */
    private fun prunePics() {
        val now = System.currentTimeMillis()
        if (!changed && now - prefs.lastPrune in 0 until DAY_MS) return
        com.opensolr.notes.data.Pics.prune(context, db.picIds())
        changed = false
        prefs.lastPrune = now
    }

    /** After a save or a delete: the same call, with the index this phone already knows; nothing before the first full sync. */
    suspend fun push(): String? = lock.withLock {
        if (!prefs.signedIn) return@withLock null
        val connection = IndexConnection.fromJson(prefs.connectionJson)?.takeIf { it.indexName == prefs.indexName } ?: return@withLock null
        try {
            sync(connection.indexName)
        } catch (e: IndexMissingException) {
            e.message
        }
    }

    /** notes_sync until nothing is left to send and the last page is read; null when all went through, else what failed. */
    private suspend fun sync(name: String, links: Boolean = false): String? {
        val mine = era
        if (!prefs.signedIn) return null
        var askLinks = links
        val cursor = prefs.syncCursor.split('|').takeIf { it.size == 2 && it[0] == name }
        var since = cursor?.get(1)?.toLongOrNull() ?: 0L
        // the first sync with this index: this phone's order goes up with its notes (the last device to order wins)
        if (cursor == null) db.markPlacedUnsynced()
        var rounds = 0
        while (rounds++ < 400) {
            val changes = db.unsynced().take(BATCH)
            var mark = "*"
            var nextSince = 0L
            var page = 0
            var took = 0
            while (true) {
                val have = db.count()
                val sent = if (page == 0) changes else emptyList()
                // the pictures of the notes being saved go right before them, so a note never reaches the index without its pictures
                if (sent.isNotEmpty()) {
                    val ids = sent.filter { !it.deleted }.flatMap { com.opensolr.notes.data.Pics.idsIn(it.text) }.toSet()
                    com.opensolr.notes.data.Pics.send(context, api, name, ids)?.let { return it }
                }
                val a = try {
                    api.notesSync(name, sent, db.knownIds(sent.map { it.id }), since, mark, have, links = askLinks)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IndexMissingException) {
                    throw e
                } catch (e: Exception) {
                    return e.said(context)
                }
                if (page == 0) { nextSince = a.nextSince; took = a.saved.size + a.deleted.size + a.removed.size }
                synchronized(gate) {
                    // the account signed out while this call ran: nothing of the answer is written
                    if (era != mine) return null
                    // the linked notes came with this answer: not asked for again in this sync
                    if (askLinks) { linked = a.linked; askLinks = false }
                    apply(a, sent)
                }
                page++
                if (!a.more) break
                mark = a.mark
            }
            // only a sync that read its last page moves the cursor
            synchronized(gate) {
                if (era != mine) return null
                if (nextSince > 0) {
                    since = nextSince
                    prefs.syncCursor = "$name|$nextSince"
                }
                prefs.lastPull = System.currentTimeMillis()
            }
            if (changes.size < BATCH) return null
            // a full batch that Opensolr took none of would come back the same forever
            if (took == 0) return "Notes not accepted by the index"
        }
        return null
    }

    /** One answer written to this phone in one transaction. */
    private fun apply(a: OpensolrApi.SyncAnswer, sent: List<com.opensolr.notes.data.Note>) {
        val places = sent.associate { it.id to it.position }
        if (a.saved.isNotEmpty() || a.deleted.isNotEmpty() || a.removed.isNotEmpty() || a.notes.isNotEmpty() || a.ids != null) changed = true
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            for ((id, updated) in a.saved) db.markSynced(id, updated, places[id])
            db.markKnown(a.saved.map { it.first })
            for (id in a.deleted) db.purge(id)
            for (id in a.removed) db.forget(id)
            for (n in a.notes) if (n.id.isNotBlank()) {
                db.upsertFromIndex(n)
                // the order another device set reaches this phone even when the note's text did not change
                db.setPlace(n.id, n.position)
            }
            db.markKnown(a.notes.map { it.id })
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        a.ids?.let { db.dropMissing(it) }
        db.dropStaleKnown()
        a.connection?.let { prefs.connectionJson = it.toJson(); NotesIndex.answered(it.indexName) }
    }

    companion object {
        private val lock = Mutex()
        /** Held while an answer is written to the phone and while the phone changes accounts: never both. */
        val gate = Any()
        /** Raised when the notes of an account leave the phone: a sync started before writes nothing after. */
        @Volatile private var era = 0
        fun ended() { era++ }
        private const val DAY_MS = 86_400_000L
        /** A sync wrote, received or dropped a note since the unused pictures were last looked for (kept under [lock]). */
        private var changed = false
        /** The linked notes the last full sync brought; null when its server did not send them (asked for apart then). */
        @Volatile var linked: Set<String>? = null
        private const val BATCH = 500

        private val isoFormat get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

        fun iso(ms: Long): String = isoFormat.format(Date(ms))

        fun parseIso(s: String): Long? = runCatching { isoFormat.parse(s.substringBefore('.').removeSuffix("Z") + "Z")?.time }.getOrNull()
    }
}
