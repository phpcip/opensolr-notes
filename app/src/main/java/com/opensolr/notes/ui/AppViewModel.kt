package com.opensolr.notes.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensolr.notes.R
import com.opensolr.notes.auth.OpensolrAuth
import com.opensolr.notes.data.AppPrefs
import com.opensolr.notes.data.NoteLine
import com.opensolr.notes.data.NotesDb
import com.opensolr.notes.index.Account
import com.opensolr.notes.index.NoteSync
import com.opensolr.notes.index.NotesIndex
import com.opensolr.notes.net.OpensolrApi
import com.opensolr.notes.net.SelfUpdate
import com.opensolr.notes.net.SignInRequiredException
import com.opensolr.notes.net.UpdateCheck
import com.opensolr.notes.net.said
import com.opensolr.notes.search.AiPrompt
import com.opensolr.notes.search.Filters
import com.opensolr.notes.search.Hit
import com.opensolr.notes.search.NotesSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class Screen {
    object Setup : Screen()
    object Notes : Screen()
    data class Editor(val id: String?) : Screen()
    object Settings : Screen()
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    val prefs = AppPrefs(app)
    val db = NotesDb(app)
    val api = OpensolrApi(prefs)
    private val index = NotesIndex(app)

    // ---- note links: the note in a browser for anyone who has the link (read only or with editing), managed here ----
    suspend fun noteLinks(noteId: String) = api.noteLinks(index.name, noteId)
    suspend fun noteLinkAdd(noteId: String, write: Boolean, days: Int) = api.noteLinkAdd(index.name, noteId, write, days).also { refreshLinked() }
    suspend fun noteLinkRemove(noteId: String, token: String) = api.noteLinkRemove(index.name, noteId, token).also { refreshLinked() }

    suspend fun noteLock(noteId: String, holder: String, base: Long) = api.noteLock(index.name, noteId, holder, take = true, release = false, base = base)

    /** The editor closed: its lock let go at once, so people with a link can edit. */
    fun noteUnlock(noteId: String, holder: String) {
        viewModelScope.launch(Guard) { runCatching { withContext(Dispatchers.IO) { api.noteLock(index.name, noteId, holder, take = false, release = true, base = 0) } } }
    }

    /** The notes that have a link that still opens: a link icon on them in the list. */
    var linkedNotes by mutableStateOf<Set<String>>(emptySet()); private set

    fun refreshLinked() {
        if (!prefs.signedIn) return
        viewModelScope.launch(Guard) {
            runCatching { withContext(Dispatchers.IO) { api.noteLinks(index.name, "") } }
                .onSuccess { all -> linkedNotes = all.filter { !it.expired }.map { it.noteId }.toSet() }
        }
    }
    private val sync = NoteSync(app)
    private val searcher = NotesSearch(prefs, api)

    var signedIn by mutableStateOf(prefs.signedIn); private set
    var screen by mutableStateOf<Screen>(if (prefs.signedIn) Screen.Notes else Screen.Setup); private set
    var notes by mutableStateOf<List<NoteLine>>(emptyList()); private set
    /** The note just written for the first time, until the list has shown it at its top. */
    var fresh by mutableStateOf<String?>(null); private set
    var filters by mutableStateOf(Filters()); private set
    var query by mutableStateOf(""); private set
    var hits by mutableStateOf<List<Hit>?>(null); private set
    /** The notes of [hits], in the order the index ranked them, with their snippets; set with it, and read again with the list. */
    var found by mutableStateOf<List<Pair<NoteLine, String>>>(emptyList()); private set
    /** No page left to load: the list, or the results, are complete. */
    var notesEnd by mutableStateOf(false); private set
    var hitsEnd by mutableStateOf(false); private set
    private var loadingMore = false
    var searching by mutableStateOf(false); private set
    var syncing by mutableStateOf(false); private set
    /** A sync asked for by hand, or a pull while one runs: only these turn the spinner over the list. */
    var pulled by mutableStateOf(false); private set
    /** A spinner over the whole screen while an action runs (opening, saving, deleting a note). */
    var busy by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    var update by mutableStateOf<UpdateCheck.Update?>(null); private set
    var updateProgress by mutableStateOf<Int?>(null); private set
    var updateError by mutableStateOf<String?>(null); private set
    /** AI Hints over the search results: null until asked, then the answer as it streams in. */
    var aiText by mutableStateOf<String?>(null); private set
    var aiRunning by mutableStateOf(false); private set
    private var aiJob: Job? = null

    private val account = Account(app)

    /** Notes that were never sent, of accounts whose session ended: the sign-in page says they are here. */
    var held by mutableStateOf<List<Pair<String, Int>>>(emptyList()); private set

    /** A sign-out under way: [count] changes being sent, or that could not be sent and why. */
    data class Leaving(val sending: Boolean, val count: Int, val reason: String?)
    var leaving by mutableStateOf<Leaving?>(null); private set
    private var leaveJob: Job? = null

    /** What the open note has and the phone has not written yet: the editor sets it, the end of the session asks for it. */
    var keepOpenNote: (() -> Unit)? = null

    private var searchJob: Job? = null

    init {
        viewModelScope.launch { AppPrefs.sessionEnded.collect { if (it > 0) onSessionEnded() } }
        viewModelScope.launch(Guard) {
            withContext(Dispatchers.IO) { account.settle(); readHeld() }
            reload()
            syncNow()
        }
    }

    fun go(s: Screen) { screen = s }

    /** The editor for one note (or a new one): the spinner shows until the editor is on screen. */
    fun open(id: String?) { busy = true; screen = Screen.Editor(id) }

    fun ready() { busy = false }

    fun back() {
        screen = if (signedIn) Screen.Notes else Screen.Setup
    }

    fun freshShown() { fresh = null }

    /** The list again, as many rows as were on screen (at least a page), so the position holds. */
    fun reload() {
        val f = filters
        val have = notes
        val want = maxOf(NotesDb.PAGE, have.size)
        viewModelScope.launch(Dispatchers.IO + Guard) {
            val list = db.lines(f.from, f.to, limit = want, have = have)
            withContext(Dispatchers.Main) {
                notes = list; notesEnd = list.size < want
                // a note deleted or changed leaves the results, or changes in them, too
                hits?.let { h -> rowsOf(h).let { if (hits === h) found = it } }
            }
        }
    }

    /** The next page of notes, when the reader nears the end of the list. */
    fun loadMoreNotes() {
        if (notesEnd || loadingMore) return
        loadingMore = true
        val f = filters
        val offset = notes.size
        viewModelScope.launch(Dispatchers.IO + Guard) {
            val page = runCatching { db.lines(f.from, f.to, limit = NotesDb.PAGE, offset = offset) }
            withContext(Dispatchers.Main) {
                loadingMore = false
                page.getOrThrow().let { rows ->
                    if (notes.size != offset) return@let
                    // a sync may have put notes above since: what is shown already does not come twice
                    val shown = notes.mapTo(HashSet()) { it.id }
                    notes = notes + rows.filter { it.id !in shown }
                    notesEnd = rows.size < NotesDb.PAGE
                }
            }
        }
    }

    /** The next page of results, from the index, when the reader nears the end. */
    fun loadMoreHits() {
        val h = hits ?: return
        if (hitsEnd || searching || query.isBlank()) return
        searchJob = viewModelScope.launch(Guard) {
            searching = true
            try {
                val connection = withContext(Dispatchers.IO) { index.ensure() }
                val page = withContext(Dispatchers.IO) { searcher.search(connection, query, filters, start = h.size) }
                val all = h + page
                val rows = rowsOf(all)
                hits = all; found = rows
                hitsEnd = page.size < NotesSearch.PAGE
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.said(getApplication())
            } finally {
                searching = false
            }
        }
    }

    fun applyFilters(f: Filters) {
        filters = f
        reload()
        if (query.isNotBlank()) search(query)
    }

    /** What is typed in the search box; the search itself runs on Enter or the check button. */
    fun type(typed: String) {
        query = typed
        if (typed.isBlank()) { searchJob?.cancel(); stopAi(); hits = null; hitsEnd = false; searching = false }
    }

    fun search(typed: String = query) {
        query = typed
        searchJob?.cancel()
        stopAi()
        hitsEnd = false
        if (typed.isBlank()) { hits = null; searching = false; return }
        searchJob = viewModelScope.launch(Guard) {
            searching = true
            try {
                val connection = withContext(Dispatchers.IO) { index.ensure() }
                val page = withContext(Dispatchers.IO) { searcher.search(connection, typed, filters) }
                val rows = rowsOf(page)
                hits = page; found = rows
                hitsEnd = page.size < NotesSearch.PAGE
            } catch (e: SignInRequiredException) {
                onSessionEnded()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.said(getApplication())
            } finally {
                searching = false
            }
        }
    }

    /** AI Hints: the question is the search, the documents are the notes it found, the answer streams in. */
    fun askAi() {
        val h = hits ?: return
        val question = query.trim()
        if (question.isBlank() || h.isEmpty()) return
        aiJob?.cancel()
        aiText = ""
        aiRunning = true
        val ctx = getApplication<Application>()
        aiJob = viewModelScope.launch(Guard) {
            val me = coroutineContext[Job]
            try {
                val notes = withContext(Dispatchers.IO) { db.byIds(h.take(AiPrompt.TOP_N).map { it.id }) }
                val instruction = AiPrompt.instruction(AiPrompt.context(h, notes), question)
                val raw = StringBuilder()
                api.aiAnswer(prefs.indexName, instruction) { chunk ->
                    if (aiJob !== me) return@aiAnswer
                    raw.append(chunk)
                    aiText = raw.toString()
                }
                if (aiJob === me && raw.isBlank()) aiText = ctx.getString(R.string.ai_no_answer)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: com.opensolr.notes.net.QuotaExceededException) {
                aiText = ctx.getString(R.string.ai_off_quota)
            } catch (e: com.opensolr.notes.net.VectorNotAllowedException) {
                prefs.vectorAllowed = false
                aiText = ctx.getString(R.string.ai_off_plan)
            } catch (e: Exception) {
                aiText = e.said(ctx)
            } finally {
                if (aiJob === me) aiRunning = false
            }
        }
    }

    /** Stops the answer being written and clears it. */
    fun stopAi() {
        aiJob?.cancel()
        aiJob = null
        aiText = null
        aiRunning = false
    }

    /** The rows of [h], of the notes still on the phone. */
    private suspend fun rowsOf(h: List<Hit>): List<Pair<NoteLine, String>> {
        val have = notes + found.map { it.first }
        return withContext(Dispatchers.IO) {
            val byId = db.linesOf(h.map { it.id }, have).associateBy { it.id }
            // the index may give a note again on a later page: its row stands once
            h.distinctBy { it.id }.mapNotNull { hit -> byId[hit.id]?.let { it to hit.snippet } }
        }
    }

    /** Writes the note, then goes back to the list; the spinner covers the write. */
    fun save(id: String?, title: String, text: String, category: String) {
        busy = true
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) { db.save(id, title, text, category) }
            if (id == null) fresh = n.id
            reload()
            back()
            busy = false
            pushNow()
        }
    }

    /** The note written where it is, the editor staying open (the app going to the background); its id. */
    fun saveInPlace(id: String?, title: String, text: String, category: String): String {
        val n = db.save(id, title, text, category)
        if (id == null) fresh = n.id
        reload()
        pushNow()
        return n.id
    }

    /** A note dragged to another place: the list on screen follows the finger; the order is written when the drag ends. */
    fun move(fromId: String, toId: String) {
        val from = notes.indexOfFirst { it.id == fromId }; val to = notes.indexOfFirst { it.id == toId }
        if (from < 0 || to < 0 || from == to) return
        // The list on screen is the order; no reload here, a drag moves many times a second and reloads landing
        // out of turn put an older order back under the finger.
        notes = notes.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** The drag ended: the moved note's place written (usually that note alone) and sent, so every device shows this order. */
    fun moveDone(id: String) {
        val ids = notes.map { it.id }
        viewModelScope.launch(Guard) {
            withContext(Dispatchers.IO) { db.placeMoved(ids, id) }
            pushNow()
        }
    }

    fun delete(id: String) {
        busy = true
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.delete(id) }
            reload()
            back()
            busy = false
            pushNow()
        }
    }

    /** The picked notes deleted here at once and sent in one call; the other devices drop them at their next sync. */
    fun deleteMany(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Guard) {
            withContext(Dispatchers.IO) { db.deleteMany(ids) }
            reload()
            pushNow()
        }
    }

    /** A saved or deleted note sent on its own, in one call; the full sync waits for the next open or refresh. */
    private fun pushNow() {
        if (!prefs.signedIn) return
        viewModelScope.launch(Guard) {
            try {
                problem = withContext(Dispatchers.IO) { sync.push() }
                reload()
            } catch (e: SignInRequiredException) {
                onSessionEnded()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.said(getApplication())
            }
        }
    }

    fun syncNow(byHand: Boolean = false) {
        if (!prefs.signedIn) return
        if (byHand) pulled = true
        if (syncing) return
        viewModelScope.launch(Guard) {
            syncing = true
            try {
                val p = withContext(Dispatchers.IO) { sync.run() }
                problem = p
                reload()
                // the linked notes came with the sync in the same call; asked for apart only from a server that did not send them
                val linked = NoteSync.linked
                if (linked != null) linkedNotes = linked else refreshLinked()
            } catch (e: SignInRequiredException) {
                onSessionEnded()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.said(getApplication())
            } finally {
                syncing = false
                pulled = false
            }
        }
    }

    fun clearProblem() { problem = null }

    // ---- account ----

    fun startSignIn(context: Context) = OpensolrAuth.start(context, prefs)

    fun onAuthCallback(uri: Uri) {
        if (!OpensolrAuth.isCallback(uri)) return
        viewModelScope.launch(Guard) {
            try {
                OpensolrAuth.finish(getApplication(), uri)
                signedIn = prefs.signedIn
                screen = Screen.Notes
                withContext(Dispatchers.IO) {
                    account.settle()
                    readHeld()
                    runCatching { api.upgradeToDeviceKey() }
                }
                reload()
                syncNow()
            } catch (e: Exception) {
                problem = e.said(getApplication())
            }
        }
    }

    private suspend fun readHeld() {
        val h = db.held()
        withContext(Dispatchers.Main) { held = h }
    }

    /** Signing out leaves nothing of the account on the phone; what the index has not got is sent first. */
    fun signOut() {
        if (leaveJob?.isActive == true) return
        leaveJob = viewModelScope.launch(Guard) {
            var reason: String? = null
            try {
                val unsent = withContext(Dispatchers.IO) { db.unsentCount() }
                if (unsent > 0) {
                    leaving = Leaving(true, unsent, null)
                    reason = withContext(Dispatchers.IO) { sync.run() }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                reason = e.said(getApplication())
            }
            // the session ended on Opensolr meanwhile: that has put the unsent notes away already
            if (!signedIn) return@launch
            val left = withContext(Dispatchers.IO) { db.unsentCount() }
            if (left > 0) leaving = Leaving(false, left, reason) else leave(keepUnsent = true)
        }
    }

    /** The sign-out given up: the account stays, and so do the notes. */
    fun stay() { leaveJob?.cancel(); leaving = null; reload() }

    /** Signed out knowing that what could not be sent is lost. */
    fun signOutAnyway() = leave(keepUnsent = false)

    /** The key of this phone no longer opens the account; a newer one that took its place keeps the session. */
    private fun onSessionEnded() {
        if (!signedIn || prefs.email.isNotEmpty()) return
        keepOpenNote?.invoke()
        leave(keepUnsent = true)
    }

    private fun leave(keepUnsent: Boolean) {
        searchJob?.cancel()
        stopAi()
        signedIn = false
        leaving = null
        busy = true
        screen = Screen.Setup
        viewModelScope.launch(Guard) {
            try {
                withContext(Dispatchers.IO) { account.leave(keepUnsent); readHeld() }
            } finally {
                notes = emptyList()
                filters = Filters()
                query = ""
                hits = null
                found = emptyList()
                fresh = null
                problem = null
                linkedNotes = emptySet()
                busy = false
            }
        }
    }

    /** search.opensolr.com/<index>: the hosted page, opened with the account's address and 2FA code. */
    fun searchPageUrl(): String? = prefs.indexName.takeIf { it.isNotBlank() }?.let { "https://search.opensolr.com/$it" }

    // ---- updates ----

    /** True while a check asked for by hand runs; [upToDate] is set when it found nothing newer. */
    var checkingUpdate by mutableStateOf(false); private set
    var upToDate by mutableStateOf(false); private set

    fun checkForUpdate(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - prefs.lastUpdateCheck < 6 * 3600_000L && update == null) return
        viewModelScope.launch(Guard) {
            prefs.lastUpdateCheck = System.currentTimeMillis()
            if (force) { checkingUpdate = true; upToDate = false; updateError = null }
            val r = UpdateCheck.check()
            r.getOrNull()?.let { update = it }
            if (force) {
                checkingUpdate = false
                if (r.isFailure) updateError = r.exceptionOrNull()?.message else if (r.getOrNull() == null) upToDate = true
            }
        }
    }

    fun installUpdate(context: Context) {
        val u = update ?: return
        viewModelScope.launch(Guard) {
            updateError = null
            updateProgress = 0
            when (val o = SelfUpdate.downloadAndInstall(context, u.apkUrl) { updateProgress = it }) {
                is SelfUpdate.Outcome.NeedsPermission -> { updateProgress = null; SelfUpdate.openInstallPermission(context) }
                is SelfUpdate.Outcome.Failed -> { updateProgress = null; updateError = o.message }
                is SelfUpdate.Outcome.Invalid -> { updateProgress = null; updateError = "The download was not a valid update" }
                is SelfUpdate.Outcome.Started -> updateProgress = null
            }
        }
    }
}
