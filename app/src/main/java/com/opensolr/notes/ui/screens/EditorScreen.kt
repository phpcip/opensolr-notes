package com.opensolr.notes.ui.screens

import com.opensolr.notes.ui.readable
import com.opensolr.notes.Outside
import androidx.lifecycle.repeatOnLifecycle
import com.opensolr.notes.ui.tile
import com.opensolr.notes.ui.tint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.launch
import com.opensolr.notes.R
import com.opensolr.notes.ui.AppViewModel
import com.opensolr.notes.ui.ConfirmDialog
import com.opensolr.notes.ui.Field
import com.opensolr.notes.ui.Find
import com.opensolr.notes.ui.FindField
import com.opensolr.notes.ui.FindHelpDialog
import com.opensolr.notes.ui.DialogButton
import com.opensolr.notes.ui.Hairline
import com.opensolr.notes.ui.IconBtn
import com.opensolr.notes.ui.Marks
import com.opensolr.notes.ui.TopBar
import com.opensolr.notes.ui.fmtDate
import com.opensolr.notes.ui.hapticClickable
import com.opensolr.notes.ui.textKeyboard
import com.opensolr.notes.ui.theme.LocalPalette

/**
 * One note: the text is what matters, the title is optional.
 * Bold, italic and underline are shown as such; the note keeps them as <b>, <i>, <u> marks.
 */
/** A box ticked: how long its change takes (ms), and the share of that in which it is drawn; the rest holds it before its line moves. */
private const val BOX_TICK_MS = 650
private const val BOX_DRAWN = 0.6f
private const val BOX_UNTICK_MS = 300
/** The characters all the undo steps of a note may hold together: 200 steps for a note up to 80,000 characters. */
private const val UNDO_CHARS = 16_000_000L

@Composable
fun EditorScreen(vm: AppViewModel, id: String?) {
    val p = LocalPalette.current
    val view = androidx.compose.ui.platform.LocalView.current
    val existing = remember(id) { id?.let { vm.db.get(it) } }
    var title by remember { mutableStateOf(existing?.title.orEmpty()) }
    var linkBusy by remember { mutableStateOf(false) }
    val opened = remember { com.opensolr.notes.ui.Checklist.ownLines(existing?.text.orEmpty()) }
    var body by remember { mutableStateOf(Marks.balance(TextFieldValue(opened, TextRange(0)))) }
    // the category is no longer edited; a note that has one keeps it
    val category = existing?.category.orEmpty()
    var confirmDelete by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // Undo and redo over the text: a run of typing is one step, a format change or a paste its own
    val undo = remember { ArrayDeque<TextFieldValue>() }
    val redo = remember { ArrayDeque<TextFieldValue>() }
    var undoCount by remember { mutableStateOf(0) }
    var redoCount by remember { mutableStateOf(0) }
    var lastEditAt by remember { mutableStateOf(0L) }
    fun remember(previous: TextFieldValue, coalesce: Boolean) {
        val now = System.currentTimeMillis()
        if (!(coalesce && now - lastEditAt < 700 && undo.isNotEmpty())) {
            undo.addLast(previous)
            // a very long note keeps fewer steps, never less than 20: each is the whole text
            while (undo.size > 200 || (undo.size > 20 && undo.sumOf { it.text.length.toLong() } > UNDO_CHARS)) undo.removeFirst()
        }
        lastEditAt = now
        redo.clear()
        undoCount = undo.size; redoCount = 0
    }
    fun edit(v: TextFieldValue) {
        // Enter on a checklist line: the next line gets a box (or an empty item loses its box)
        // Backspace / Delete against a tag: the character the writer sees goes, never a piece of the tag
        val fixed = Marks.fixDelete(body, v)
        if (fixed != null) { if (fixed.text != body.text) remember(body, coalesce = false); body = fixed; return }
        val list = com.opensolr.notes.ui.Checklist.onEnter(body, v)
        if (list != null) { remember(body, coalesce = false); body = list; return }
        // a selection removed across the edge of a mark: the mark's tags stay, so it neither spills over nor goes missing
        val kept = Marks.keepTags(body, v)
        if (kept != null) { remember(body, coalesce = false); body = Marks.balance(kept); return }
        if (v.text != body.text) remember(body, coalesce = kotlin.math.abs(v.text.length - body.text.length) == 1)
        body = v
    }
    fun undoNow() {
        val prev = undo.removeLastOrNull() ?: return
        redo.addLast(body); body = prev; lastEditAt = 0L
        undoCount = undo.size; redoCount = redo.size
    }
    fun redoNow() {
        val next = redo.removeLastOrNull() ?: return
        undo.addLast(body); body = next; lastEditAt = 0L
        undoCount = undo.size; redoCount = redo.size
    }
    var wrap by remember { mutableStateOf(vm.prefs.wordWrap) }
    LaunchedEffect(Unit) { vm.ready(); if (existing == null) runCatching { focus.requestFocus() } }

    // what is saved now: the note's id once written (a new note gets one at its first save), and its text and title then
    val savedId = remember { mutableStateOf(existing?.id) }
    val savedText = remember { mutableStateOf(if (existing == null) null else opened) }
    val savedTitle = remember { mutableStateOf(existing?.title) }
    fun unsaved() = body.text.isNotBlank() && (savedId.value == null || savedTitle.value != title.trim() || savedText.value != body.text)
    // every way out of the note saves it first: the back arrow, the system back (button or swipe)
    fun saveAndClose() {
        if (unsaved()) vm.save(savedId.value, title, body.text, category) else vm.back()
    }
    androidx.activity.compose.BackHandler { saveAndClose() }
    // the app left with the note open (home, another app, the screen off): written where it is, the editor stays
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val saveHere = androidx.compose.runtime.rememberUpdatedState {
        if (unsaved()) {
            savedId.value = vm.saveInPlace(savedId.value, title, body.text, category)
            savedText.value = body.text; savedTitle.value = title.trim()
        }
    }
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) saveHere.value()
        }
        lifecycle.addObserver(obs)
        val keep = { saveHere.value() }
        vm.keepOpenNote = keep
        onDispose { lifecycle.removeObserver(obs); if (vm.keepOpenNote === keep) vm.keepOpenNote = null }
    }

    /**
     * B / I / U: text outside a pair of that mark gets wrapped (no selection: an empty pair is opened and the cursor
     * put inside, so what is typed next carries the mark). Inside a pair, the selection loses the mark and the rest of
     * the run keeps it; a bare cursor inside a pair ends the run there, so what is typed next is plain.
     */
    fun mark(tag: String) {
        val v = body
        val t = v.text
        val s = v.selection.min; val e = v.selection.max
        val open = "<$tag>"; val close = "</$tag>"
        // the pair the selection sits in, if any: the last open before it with no close in between, and the first close after it
        val openAt = t.lastIndexOf(open, s - 1).takeIf { it >= 0 && t.indexOf(close, it).let { c -> c < 0 || c >= s } }
        val closeAt = if (openAt != null) t.indexOf(close, maxOf(e, openAt + open.length)) else -1
        remember(v, coalesce = false)
        body = Marks.balance(if (openAt != null && closeAt >= 0) {
            val before = t.substring(openAt + open.length, s)
            val sel = t.substring(s, e)
            val after = t.substring(e, closeAt)
            val head = if (before.isEmpty()) "" else open + before + close
            val tail = if (after.isEmpty()) "" else open + after + close
            val at = openAt + head.length
            TextFieldValue(t.substring(0, openAt) + head + sel + tail + t.substring(closeAt + close.length), TextRange(at, at + sel.length))
        } else {
            val inner = t.substring(s, e)
            TextFieldValue(t.substring(0, s) + open + inner + close + t.substring(e), TextRange(s + open.length, s + open.length + inner.length))
        })
    }

    /** Whether B / I / U is on where the cursor (the selection's start) is: inside a pair of that mark, an empty one too. */
    fun markOn(tag: String): Boolean {
        val t = body.text
        val s = body.selection.min
        val openAt = t.lastIndexOf("<$tag>", s - 1)
        if (openAt < 0) return false
        val c = t.indexOf("</$tag>", openAt)
        return c < 0 || c >= s
    }
    val marksOn = remember(body.text, body.selection) { listOf("b", "i", "u").filter { markOn(it) }.toSet() }

    // The link around the selection, if there is one: where its tags are in the text and its address
    data class LinkAt(val openStart: Int, val openEnd: Int, val closeStart: Int, val closeEnd: Int, val url: String)
    fun linkAt(): LinkAt? {
        val t = body.text
        val s = body.selection.min; val e = body.selection.max
        val openRe = Regex("<a\\b((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)>", RegexOption.IGNORE_CASE)
        for (m in openRe.findAll(t)) {
            if (m.range.first > s) break
            val close = t.indexOf("</a>", m.range.last + 1, ignoreCase = true)
            if (close < 0) continue
            if (s >= m.range.first && e <= close + 4) return LinkAt(m.range.first, m.range.last + 1, close, close + 4, com.opensolr.notes.data.NoteText.href(m.groupValues[1]))
        }
        return null
    }
    // A note with a link: every 5 seconds this editor holds the note's lock (people with the link wait while it is open),
    // learns whether one of them edits it now, and takes a newer save of theirs while nothing was changed here.
    if (existing != null && existing.id in vm.linkedNotes) {
        val holder = remember(existing.id) { java.util.UUID.randomUUID().toString().replace("-", "") }
        var loaded by remember(existing.id) { mutableStateOf(body.text) }
        val editorLife = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(existing.id) {
            var base = existing.updatedAt
            // only while the editor is on screen: in the background or with the screen off no call goes out (the lock
            // then lapses on its own, so people with the link are not kept waiting), and it is taken again on return
            editorLife.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                runCatching { vm.noteLock(existing.id, holder, base) }.onSuccess { st ->
                    linkBusy = st.busy
                    val newer = st.text
                    if (newer != null && st.updated > base && body.text == loaded) {
                        body = Marks.balance(TextFieldValue(newer, TextRange(minOf(body.selection.start, newer.length))))
                        loaded = body.text
                        st.title?.let { title = it }
                    }
                    if (st.updated > base) base = st.updated
                }
                kotlinx.coroutines.delay(5000)
            }
            }
        }
        androidx.compose.runtime.DisposableEffect(existing.id) { onDispose { vm.noteUnlock(existing.id, holder) } }
    }
    var linkDialog by remember { mutableStateOf<LinkAt?>(null) }
    var linkOpen by remember { mutableStateOf(false) }
    var linkUrl by remember { mutableStateOf("") }
    var linkText by remember { mutableStateOf("") }
    var linkTextAtOpen by remember { mutableStateOf("") }
    fun attr(u: String) = u.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
    /** The address as typed, made a full one: https:// in front of a bare host, mailto: in front of an address. */
    fun fullUrl(u: String): String {
        val v = u.trim()
        if (Regex("^(https?:|mailto:)", RegexOption.IGNORE_CASE).containsMatchIn(v)) return v
        return if (Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(v)) "mailto:$v" else "https://$v"
    }
    fun escText(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    /** The link written into the note: its tag around the text (the text as it was when left unchanged, so its marks stay). */
    fun applyLink() {
        val url = linkUrl.trim()
        linkOpen = false
        if (url.isEmpty()) return
        val full = fullUrl(url)
        val t = body.text
        val a = linkDialog
        val tag = "<a href=\"" + attr(full) + "\">"
        val typed = linkText.trim()
        val changed = typed != linkTextAtOpen.trim()
        val (s0, e0) = when {
            a != null -> a.openStart to a.closeEnd
            else -> body.selection.min to body.selection.max
        }
        val inner = when {
            a != null && !changed -> t.substring(a.openEnd, a.closeStart)
            a == null && !changed && e0 > s0 -> t.substring(s0, e0)
            typed.isNotEmpty() -> escText(typed)
            else -> escText(full.removePrefix("mailto:"))
        }
        val ins = tag + inner + "</a>"
        remember(body, coalesce = false)
        body = Marks.balance(TextFieldValue(t.substring(0, s0) + ins + t.substring(e0), TextRange(s0 + ins.length)))
    }
    fun removeLink() {
        val a = linkDialog ?: return
        linkOpen = false
        val t = body.text
        val inner = t.substring(a.openEnd, a.closeStart)
        remember(body, coalesce = false)
        body = Marks.balance(TextFieldValue(t.substring(0, a.openStart) + inner + t.substring(a.closeEnd), TextRange(a.openStart, a.openStart + inner.length)))
    }
    val context = androidx.compose.ui.platform.LocalContext.current

    // A picture: picked from the gallery or taken with the camera, cropped, made 720p, kept on the phone until the sync
    // sends it, and put in the note where the cursor is, on a line of its own
    var picChoose by remember { mutableStateOf(false) }
    val picScope = androidx.compose.runtime.rememberCoroutineScope()
    // the picture picked by a tap (its frame and corner); Cut and Copy in the toolbar act on it
    val picPicked = remember { mutableStateOf<String?>(null) }
    val osClip = remember { context.getSystemService(android.content.ClipboardManager::class.java) }
    fun picTag(id: String): MatchResult? = Regex("""<img\b[^>]*\bsrc\s*=\s*["']pic:$id["'][^>]*>""", RegexOption.IGNORE_CASE).find(body.text)
    fun copyPic(id: String) {
        val m = picTag(id) ?: return
        osClip?.setPrimaryClip(android.content.ClipData.newHtmlText(PlainClipboard.LABEL, "[image]", m.value))
    }
    fun deletePic(id: String) {
        val m = picTag(id) ?: return
        val t = body.text
        var s0 = m.range.first; var e0 = m.range.last + 1
        // a picture alone on its line takes its line with it
        if ((s0 == 0 || t[s0 - 1] == '\n') && e0 < t.length && t[e0] == '\n') e0++
        remember(body, coalesce = false)
        body = Marks.balance(TextFieldValue(t.substring(0, s0) + t.substring(e0), TextRange(s0)))
        picPicked.value = null
    }
    fun cutPic(id: String) { if (picTag(id) != null) { copyPic(id); deletePic(id) } }
    fun pasteHere() {
        val clip = osClip?.primaryClip ?: return
        if (clip.itemCount == 0) return
        val item = clip.getItemAt(0)
        val raw = if (clip.description?.label == PlainClipboard.LABEL && item.htmlText != null) item.htmlText
            else com.opensolr.notes.ui.Checklist.fromPlain(item.coerceToText(context).toString())
        if (raw.isEmpty()) return
        com.opensolr.notes.data.Pics.idsIn(raw).takeIf { it.isNotEmpty() }?.let { ids -> picScope.launch { ids.forEach { com.opensolr.notes.data.Pics.hold(context, vm.api, vm.prefs.indexName, it) } } }
        val t = body.text
        val s0 = body.selection.min; val e0 = body.selection.max
        remember(body, coalesce = false)
        body = Marks.balance(TextFieldValue(t.substring(0, s0) + raw + t.substring(e0), TextRange(s0 + raw.length)))
        picPicked.value = null
    }
    var picFull by remember { mutableStateOf<String?>(null) }
    var cropBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var picFailed by remember { mutableStateOf(false) }
    fun openForCrop(uri: android.net.Uri) {
        picScope.launch {
            val b = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.opensolr.notes.ui.loadForCrop(context, uri) }
            if (b == null) picFailed = true else cropBitmap = b
        }
    }
    val pickPic = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { openForCrop(it) }
    }
    val camFile = remember { java.io.File(context.cacheDir, "camera").apply { mkdirs() }.let { java.io.File(it, "shot.jpg") } }
    val camUri = remember { androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", camFile) }
    val takePic = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { ok ->
        if (ok) openForCrop(camUri)
    }
    fun insertPic(src: android.graphics.Bitmap, crop: android.graphics.Rect?) {
        picScope.launch {
            val id = com.opensolr.notes.data.Pics.newId()
            val made = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.opensolr.notes.data.Pics.jpeg(src, crop).also { com.opensolr.notes.data.Pics.add(context, id, it.first) } }.getOrNull()
            }
            camFile.delete()
            if (made == null) { picFailed = true; return@launch }
            val t = body.text
            val s0 = body.selection.min; val e0 = body.selection.max
            // right after a picture made smaller, the new one goes next to it, in its row, at the same size;
            // anywhere else it comes at its full size, on a row of its own
            val prev = Regex("""<img\b[^>]*\bdata-size\s*=\s*["']?(\d+)["']?[^>]*>[ \t]*$""", RegexOption.IGNORE_CASE).find(t.substring(0, s0))
            val size = prev?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 10..99 }
            val before = if (size == null && s0 > 0 && t[s0 - 1] != '\n') "\n" else ""
            val after = if (e0 < t.length && t[e0] == '\n') "" else "\n"
            val tag = "<img src=\"pic:" + id + "\" width=\"" + made.second + "\" height=\"" + made.third + "\"" + (if (size != null) " data-size=\"$size\"" else "") + ">"
            val ins = before + tag + after
            remember(body, coalesce = false)
            // the cursor right after the picture, in its row: another picture put there goes next to it
            body = Marks.balance(TextFieldValue(t.substring(0, s0) + ins + t.substring(e0), TextRange(s0 + before.length + tag.length)))
        }
    }

    // Find in the note: the pattern runs over the text as it reads; the current match is the one scrolled to
    var findQuery by remember { mutableStateOf("") }
    var findAt by remember { mutableStateOf(0) }
    var findFocused by remember { mutableStateOf(false) }
    var findHelp by remember { mutableStateOf(false) }
    var findJump by remember { mutableStateOf(0) }
    val dens = androidx.compose.ui.platform.LocalDensity.current
    // as wide as the last open note was, until this one is measured: its pictures have their size in the first layout already
    var viewportW by remember { mutableStateOf(lastWidth?.takeIf { it.density == dens.density && it.fontScale == dens.fontScale }?.px ?: 0) }
    // a picture's line: as wide as the text box at most (less the grips' room), never larger than the picture
    // how wide the placeholder block really is on this phone, per em (measured on the laid out note, below)
    var picAdvance by remember { mutableStateOf(0.6f) }
    val picLayout = remember(viewportW, dens, picAdvance) {
        if (viewportW <= 0) null else Marks.PicLayout((viewportW - with(dens) { 34.dp.toPx() }).coerceAtLeast(1f), dens.density, dens.fontScale, picAdvance)
    }
    // the note as it reads and where each of its characters went, worked out once for every text; the text field shows this very one
    val reads = remember(body.text, picLayout, p.muted) { Marks.render(body.text, picLayout, spaced = true, done = p.muted) }
    val shown = reads.first.text
    val found = remember(shown, findQuery) { Find.run(shown, findQuery) }
    fun findGo(i: Int) {
        val n = found.ranges.size
        if (n == 0) return
        findAt = ((i % n) + n) % n
        findJump++
    }
    // a new pattern starts at the first match from the cursor on; an edit keeps the current match in range
    LaunchedEffect(findQuery) {
        val map = reads.second
        val cursor = map[body.selection.start.coerceIn(0, map.size - 1)]
        val i = found.ranges.indexOfFirst { it.first >= cursor }
        findAt = if (i >= 0) i else 0
        findJump++
    }
    LaunchedEffect(found) { if (findAt >= found.ranges.size) findAt = 0 }

    Column(Modifier.fillMaxSize()) {
        TopBar(
            if (existing == null) stringResource(R.string.new_note) else stringResource(R.string.edit_note), onBack = { saveAndClose() },
            middle = {
                FindField(
                    query = findQuery, onQuery = { findQuery = it },
                    count = found.ranges.size, current = findAt, error = found.error,
                    onPrev = { findGo(findAt - 1) }, onNext = { findGo(findAt + 1) }, onHelp = { findHelp = true },
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp).onFocusChanged { findFocused = it.hasFocus },
                )
            },
        ) {
            IconBtn(R.drawable.ic_share, { sharing = true }, enabled = body.text.isNotBlank(), contentDescription = stringResource(R.string.share))
            if (existing != null) IconBtn(R.drawable.ic_delete, { confirmDelete = true })
            IconBtn(R.drawable.ic_check, { saveAndClose() }, strong = true, enabled = body.text.isNotBlank())
        }
        // The B / I / U row stays put under the top bar while the note scrolls.
        FormatRow(
            on = marksOn, onTag = { mark(it) }, onChecklist = { remember(body, coalesce = false); body = com.opensolr.notes.ui.Checklist.toggleLines(body) }, onLink = {
                // tags crossing the link (<b><a>x</b></a>) are put in order first, so changing its text keeps every other mark closed
                body = Marks.balance(body)
                linkDialog = linkAt()
                linkUrl = linkDialog?.url.orEmpty()
                linkText = linkDialog?.let { com.opensolr.notes.data.NoteText.plain(body.text.substring(it.openEnd, it.closeStart)) }
                    ?: com.opensolr.notes.data.NoteText.plain(body.text.substring(body.selection.min, body.selection.max))
                linkTextAtOpen = linkText
                linkOpen = true
            }, onPicture = { picChoose = true },
            picked = picPicked.value != null,
            onCut = { picPicked.value?.let { cutPic(it) } }, onCopy = { picPicked.value?.let { copyPic(it) } }, onPaste = { pasteHere() }, onDelete = { picPicked.value?.let { deletePic(it) } }, wrap = wrap, onWrap = { wrap = !wrap; vm.prefs.wordWrap = wrap },
            canUndo = undoCount > 0, canRedo = redoCount > 0, onUndo = { undoNow() }, onRedo = { redoNow() },
        )
        Hairline()
        // someone with a link edits this note now: the owner is told, never stopped
        if (linkBusy) {
            Text(stringResource(R.string.link_busy), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.accent,
                modifier = Modifier.fillMaxWidth().background(p.band).padding(horizontal = 16.dp, vertical = 10.dp))
            Hairline()
        }
        // The title stays put; the text takes the rest of the screen and scrolls inside its own box
        Column(Modifier.fillMaxSize()) {
            Field(value = title, onChange = { title = it }, hint = stringResource(R.string.title_hint), modifier = Modifier.readable().fillMaxWidth())
            Hairline()
            // the app's own face at normal weight, so B stands out from it
            val mono = MaterialTheme.typography.bodyMedium.copy(color = p.ink, fontWeight = FontWeight.Thin, lineHeight = MaterialTheme.typography.bodyMedium.fontSize * 1.6f)
            // the same lines in a box of another height are no news: nothing of what is placed by them is worked out again
            var layout by remember { mutableStateOf<TextLayoutResult?>(null, SAME_LINES) }
            val multiTap = remember { MultiTap() }
            val scroll = rememberScrollState()
            var viewportH by remember { mutableStateOf(0) }
            val hScroll = rememberScrollState()
            // a checklist line held by its box and dragged: the line, the gap it would land in, where every line starts on screen
            var dragLine by remember { mutableStateOf(-1) }
            var dropAt by remember { mutableStateOf(-1) }
            var dragTops by remember { mutableStateOf(FloatArray(0)) }
            var dragViewY by remember { mutableStateOf(0f) }
            // the finger that held a box long enough to move its line: lifting it is not a tap on the box
            val heldFinger = remember { longArrayOf(-1L) }
            fun dropFor(contentY: Float): Int {
                var best = 0
                for (i in dragTops.indices) if (kotlin.math.abs(dragTops[i] - contentY) < kotlin.math.abs(dragTops[best] - contentY)) best = i
                return best
            }
            fun beginDrag(tagAt: Int, l: TextLayoutResult, viewY: Float): Int {
                val text = body.text
                val starts = com.opensolr.notes.ui.Checklist.lineStarts(text)
                val from = starts.indexOfLast { it <= tagAt }
                val (_, map) = Marks.render(text, spaced = true)
                val max = l.layoutInput.text.length
                val tops = FloatArray(starts.size + 1)
                for (i in starts.indices) tops[i] = l.getLineTop(l.getLineForOffset(map[starts[i]].coerceIn(0, max)))
                tops[starts.size] = l.getLineBottom(l.getLineForOffset(max))
                dragTops = tops
                dragViewY = viewY
                dropAt = from
                dragLine = from
                com.opensolr.notes.ui.Haptics.grab(view)
                return from
            }
            fun dropDrag(from: Int, text: String) {
                if (body.text != text) return
                com.opensolr.notes.ui.Checklist.moveLine(body, from, dropAt)?.let { moved ->
                    remember(body, coalesce = false)
                    body = Marks.balance(moved)
                    com.opensolr.notes.ui.Haptics.tick(view, true)
                }
            }
            val hasBoxes = remember(reads) { reads.first.hasStringAnnotations(Marks.BOX, 0, reads.first.length) }
            // a checklist box laid out, drawn over its character as big as the item's words leave room for: which one of the
            // note it is, where its tag is in the text, ticked or not, the box and the larger area a finger hits it in, and the
            // top and bottom of its line (in the laid out note)
            data class BoxMark(val nth: Int, val tag: Int, val on: Boolean, val box: Rect, val hit: Rect, val top: Float, val bottom: Float)
            val boxDens = androidx.compose.ui.platform.LocalDensity.current
            // how many whole views the note is scrolled down
            val viewsDown = remember { derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) { if (viewportH > 0) scroll.value / viewportH else 0 } }
            // only the boxes in view and up to a view above and below it are measured, again at every whole view scrolled
            val boxMarks = remember(boxDens, mono.fontSize) { derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
                val l = layout
                val boxes = l?.layoutInput?.text?.getStringAnnotations(Marks.BOX, 0, l.layoutInput.text.length).orEmpty()
                if (l == null || viewportH <= 0 || boxes.isEmpty()) emptyList() else {
                    val t = l.layoutInput.text
                    val textPx = with(boxDens) { mono.fontSize.toPx() }
                    val reach = with(boxDens) { 14.dp.toPx() }
                    val from = l.getLineStart(l.getLineForVerticalPosition((viewsDown.value - 1f) * viewportH))
                    val to = l.getLineEnd(l.getLineForVerticalPosition((viewsDown.value + 3f) * viewportH))
                    boxes.withIndex().filter { it.value.start in from until to }.map { (nth, a) ->
                        val line = l.getLineForOffset(a.start)
                        val left = l.getBoundingBox(a.start).left
                        val wordsAt = if (a.end < t.length && Marks.isSpace(t[a.end])) a.end + 1 else a.end
                        val words = if (l.getLineForOffset(wordsAt) == line) l.getHorizontalPosition(wordsAt, true) else left + textPx * 2f
                        val side = minOf(textPx * 1.5f, words - left - textPx * 0.45f).coerceAtLeast(textPx)
                        // centred on the middle of the item's letters, a little over its baseline
                        val cy = l.getLineBaseline(line) - textPx * 0.36f
                        val box = Rect(left, cy - side / 2f, left + side, cy + side / 2f)
                        BoxMark(nth, a.item.toInt(), t[a.start] == Marks.BOX_ON, box, Rect(box.left - reach, box.top - reach, maxOf(box.right, minOf(box.right + reach, words)), box.bottom + reach), l.getLineTop(line), l.getLineBottom(line))
                    }
                }
            } }
            val boxMarksNow = androidx.compose.runtime.rememberUpdatedState(boxMarks)
            // the box under a finger (in the laid out note): the nearest one whose area it is in
            fun boxUnder(at: Offset): BoxMark? = boxMarksNow.value.value.filter { it.hit.contains(at) }.minByOrNull { (it.box.center - at).getDistanceSquared() }
            // the box tapped last pops as it fills in (or empties) and its tick draws itself
            var boxAnim by remember { mutableStateOf(-1) }
            val boxTick = remember { androidx.compose.animation.core.Animatable(1f) }
            val boxScope = androidx.compose.runtime.rememberCoroutineScope()
            // a box just ticked or unticked: the text that made, where its tag is, and where its line goes once it is drawn
            // (ticked: to the end of its list; unticked: back to [at], its place in its list when it was ticked)
            class Settle(val text: String, val tag: Int, val ticked: Boolean, val at: Int?)
            val settling = remember { arrayOfNulls<Settle>(1) }
            fun settleNow(): ((Int) -> Int)? {
                val st = settling[0] ?: return null
                settling[0] = null
                if (body.text != st.text) return null
                val moved = (if (st.ticked) com.opensolr.notes.ui.Checklist.sinkTicked(body, st.tag)
                    else st.at?.let { com.opensolr.notes.ui.Checklist.restoreUnticked(body, st.tag, it) }) ?: return null
                body = moved.value
                if (boxAnim == st.tag) boxAnim = moved.map(st.tag)
                return moved.map
            }
            // held near the top or bottom edge, the note scrolls under the finger
            LaunchedEffect(dragLine >= 0) {
                if (dragLine < 0) return@LaunchedEffect
                while (dragLine >= 0) {
                    androidx.compose.runtime.withFrameNanos { }
                    val edge = viewportH * 0.12f
                    val step = when {
                        dragViewY < edge -> -(edge - dragViewY) / 4f
                        dragViewY > viewportH - edge -> (dragViewY - (viewportH - edge)) / 4f
                        else -> 0f
                    }
                    if (step != 0f) {
                        scroll.scrollTo((scroll.value + step.toInt()).coerceIn(0, scroll.maxValue))
                        if (dragLine >= 0) dropAt = dropFor(dragViewY + scroll.value)
                    }
                }
            }
            val imeBottom = com.opensolr.notes.ui.keyboardHeight()
            // The line with the cursor stays in view: three lines under it when the keyboard comes up, and when the cursor
            // moves the text scrolls only if that line left the view, so a tap puts the cursor where the finger landed
            val cameUp = remember { CameUp(imeBottom, body.selection) }
            val densityNow = androidx.compose.ui.platform.LocalDensity.current
            LaunchedEffect(body.selection, imeBottom, viewportH, layout) {
                val l = layout ?: return@LaunchedEffect
                // the room under the line lasts until the cursor moves: the text box gets its new height a moment after the keyboard
                if (imeBottom != cameUp.ime) cameUp.room = imeBottom > 0 else if (body.selection != cameUp.cursor) cameUp.room = false
                cameUp.ime = imeBottom; cameUp.cursor = body.selection
                // while the find box is being typed in, the view follows the match, not the cursor
                if (findFocused) return@LaunchedEffect
                if (viewportH <= 0 || l.lineCount == 0) return@LaunchedEffect
                val map = reads.second
                val at = map[body.selection.end.coerceIn(0, map.size - 1)].coerceIn(0, l.layoutInput.text.length)
                val line = l.getLineForOffset(at)
                var top = l.getLineTop(line); val bottom = l.getLineBottom(line)
                // in a row of pictures the cursor is a line of text at the row's bottom, not the whole row: only that is kept in view
                val textH = with(densityNow) { mono.fontSize.toPx() } * 1.6f
                val ls = l.getLineStart(line)
                if (l.layoutInput.text.getStringAnnotations(Marks.PIC, ls, maxOf(ls + 1, l.getLineEnd(line))).isNotEmpty()) top = bottom - textH
                val lineH = minOf((bottom - top).coerceAtLeast(1f), textH)
                // when the keyboard comes up, a little room under the cursor's line, never so much that the line leaves the view
                val room = if (cameUp.room) (viewportH - lineH).coerceIn(0f, 3 * lineH) else 0f
                val wanted = bottom + room - viewportH
                when {
                    wanted > scroll.value -> scroll.animateScrollTo(wanted.toInt().coerceIn(0, scroll.maxValue))
                    top < scroll.value -> scroll.animateScrollTo(top.toInt().coerceAtLeast(0))
                }
            }
            // the current match brought into view, a third of the way down (and across, when lines run on)
            LaunchedEffect(findJump, viewportH, layout) {
                val l = layout ?: return@LaunchedEffect
                val r = found.ranges.getOrNull(findAt) ?: return@LaunchedEffect
                if (viewportH <= 0 || r.first > l.layoutInput.text.length) return@LaunchedEffect
                val line = l.getLineForOffset(r.first)
                val top = l.getLineTop(line); val bottom = l.getLineBottom(line)
                if (top < scroll.value || bottom > scroll.value + viewportH) scroll.animateScrollTo((top - viewportH / 3f).toInt().coerceIn(0, scroll.maxValue))
                if (!wrap && viewportW > 0) {
                    val x = l.getHorizontalPosition(r.first, true)
                    if (x < hScroll.value || x > hScroll.value + viewportW) hScroll.animateScrollTo((x - viewportW / 3f).toInt().coerceIn(0, hScroll.maxValue))
                }
            }
            // a tap on a link: its address and where it is in the note, for "Open link" under it (the cursor still goes where the finger landed)
            var tapLink by remember { mutableStateOf<Pair<String, androidx.compose.ui.unit.IntOffset>?>(null) }
            LaunchedEffect(body.text) { tapLink = null }
            val all = p.accent.copy(alpha = 0.22f)
            // measured once: the block's width is linear in its size, so one correction is exact (more would only chase rounding)
            var picMeasured by remember { mutableStateOf(false) }
            val transform = remember(found, findAt, all, p.accent, p.onAccent, reads) {
                if (found.ranges.isEmpty()) Marks.transformation(picLayout, p.muted, body.text, reads)
                else Find.transformation(found.ranges, findAt, all, p.accent, p.onAccent, picLayout, p.muted, body.text, reads)
            }
            // the selection on screen, to tint the pictures inside it
            val picSel = remember(body.text, body.selection) {
                val map = reads.second
                map[body.selection.min.coerceIn(0, map.size - 1)] to map[body.selection.max.coerceIn(0, map.size - 1)]
            }
            val picAt = remember(layout) {
                val l = layout
                if (l == null) emptyMap() else l.layoutInput.text.getStringAnnotations(Marks.PIC, 0, l.layoutInput.text.length).associate { it.item to it.start }
            }
            // every picture laid out: its id and size, how many times it came before in the note, where its line starts, and where it starts in that line
            data class PicRow(val item: String, val nth: Int, val top: Float, val bottom: Float, val x: Float)
            val shownPics = remember { com.opensolr.notes.ui.ShownPics() }
            val picRows = remember(layout) {
                val l = layout
                val times = HashMap<String, Int>()
                if (l == null) emptyList() else l.layoutInput.text.getStringAnnotations(Marks.PIC, 0, l.layoutInput.text.length).map { a ->
                    val at = a.start.coerceIn(0, l.layoutInput.text.length)
                    val line = l.getLineForOffset(at)
                    val id = a.item.substringBefore('|')
                    val nth = times[id] ?: 0
                    times[id] = nth + 1
                    PicRow(a.item, nth, l.getLineTop(line), l.getLineBottom(line), l.getHorizontalPosition(at, true))
                }
            }
            // the placeholder of the first picture measured: when it is not as wide as asked, the block's width per em is corrected
            LaunchedEffect(layout) {
                if (picMeasured) return@LaunchedEffect
                val l = layout ?: return@LaunchedEffect
                val pl = picLayout ?: return@LaunchedEffect
                val a = l.layoutInput.text.getStringAnnotations(Marks.PIC, 0, l.layoutInput.text.length).firstOrNull() ?: return@LaunchedEffect
                if (a.end > l.layoutInput.text.length || l.getLineForOffset(a.start) != l.getLineForOffset(a.end - 1)) return@LaunchedEffect
                val pp = a.item.split('|')
                val sz = pp.getOrNull(3)?.toIntOrNull() ?: 0
                val asked = pl.widthPx(pp.getOrNull(1)?.toIntOrNull() ?: 0, pp.getOrNull(2)?.toIntOrNull() ?: 0, sz) + (if (sz in 10..99) Marks.PIC_GAP_DP * pl.density else 0f)
                val got = l.getBoundingBox(a.end - 1).right - l.getBoundingBox(a.start).left
                if (asked <= 0f || got <= 0f) return@LaunchedEffect
                picMeasured = true
                if (kotlin.math.abs(got - asked) > 1.5f) picAdvance = (picAdvance * got / asked).coerceIn(0.2f, 1.5f)
            }
            // the picture tapped: framed, with a corner to drag; the size being dragged to (px), shown until it is let go
            val picOnNow = picPicked
            var picOn by picOnNow
            // the picture open at its full size, over the screen (a second tap on the picture already picked)
            var picDrag by remember { mutableStateOf<Float?>(null) }
            // the cursor in a row of pictures: the field would draw it as tall as the row; it is drawn as tall as a line of text instead
            val cursorRect = remember(layout, body.selection) {
                val l = layout
                if (l == null || !body.selection.collapsed) null else {
                    val map = reads.second
                    val at = map[body.selection.start.coerceIn(0, map.size - 1)].coerceIn(0, l.layoutInput.text.length)
                    val line = l.getLineForOffset(at)
                    val ls = l.getLineStart(line); val le = l.getLineEnd(line)
                    if (l.layoutInput.text.getStringAnnotations(Marks.PIC, ls, maxOf(ls + 1, le)).isEmpty()) null
                    else androidx.compose.ui.geometry.Rect(l.getHorizontalPosition(at, true), l.getLineTop(line), 0f, l.getLineBottom(line))
                }
            }
            val cursorInPicRow = cursorRect != null
            val picLayoutNow = androidx.compose.runtime.rememberUpdatedState(picLayout)
            val picRowsNow = androidx.compose.runtime.rememberUpdatedState(picRows)
            Box(Modifier.fillMaxWidth().weight(1f).then(if (wrap) Modifier.readable() else Modifier).clipToBounds().padding(horizontal = 12.dp, vertical = 11.dp).onSizeChanged { viewportH = it.height; viewportW = it.width; lastWidth = LastWidth(dens.density, dens.fontScale, it.width) }
                // a tap on a picture picks it: its frame and its corner, no cursor and no keyboard (the text never gets that tap);
                // a tap anywhere else lets it go and goes to the text as always
                // one gesture handler for the whole note: it reads the pictures as they are now, so a resize that changes the
                // note while the finger is down is never cut short by the handler starting again
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val pl = picLayoutNow.value
                        val picRows = picRowsNow.value
                        val picOn = picOnNow.value
                        fun rectOf(r: PicRow): androidx.compose.ui.geometry.Rect {
                            val pp = r.item.split('|')
                            val w = pl!!.widthPx(pp.getOrNull(1)?.toIntOrNull() ?: 0, pp.getOrNull(2)?.toIntOrNull() ?: 0, pp.getOrNull(3)?.toIntOrNull() ?: 0)
                            val h = pl.heightPx(pp.getOrNull(1)?.toIntOrNull() ?: 0, pp.getOrNull(2)?.toIntOrNull() ?: 0, pp.getOrNull(3)?.toIntOrNull() ?: 0)
                            val x = r.x - (if (wrap) 0 else hScroll.value); val y = r.top - scroll.value
                            return androidx.compose.ui.geometry.Rect(x, y, x + w, y + h)
                        }
                        // the top-right corner of the picture already picked is its own (the drag below): at the top, the picture
                        // stays in view while it is made smaller or larger
                        val grab = 22.dp.toPx()
                        val onCorner = pl != null && picRows.firstOrNull { it.item.substringBefore('|') == picOn }?.let { r ->
                            val rc = rectOf(r); kotlin.math.abs(down.position.x - rc.right) < grab && kotlin.math.abs(down.position.y - rc.top) < grab
                        } == true
                        if (onCorner && pl != null) {
                            // the corner dragged: the picture's width follows the finger, as a share of the text's width, and the
                            // note takes each new size at once, so whatever comes after it moves along
                            down.consume()
                            val r0 = picRows.first { it.item.substringBefore('|') == picOn }
                            val start = rectOf(r0).width
                            remember(body, coalesce = false)
                            var lastPct = -1
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                c.consume()
                                val wNow = (start + (c.position.x - down.position.x)).coerceIn(pl.maxWidthPx * 0.1f, pl.maxWidthPx)
                                val pct = kotlin.math.round(wNow / pl.maxWidthPx * 100f).toInt().coerceIn(10, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    val next = Marks.withPicSize(body.text, picOn!!, pct)
                                    if (next != body.text) body = TextFieldValue(next, TextRange(body.selection.start.coerceAtMost(next.length), body.selection.end.coerceAtMost(next.length)))
                                }
                                if (!c.pressed) break
                            }
                            return@awaitEachGesture
                        }
                        val hit = if (pl == null) null else picRows.firstOrNull { rectOf(it).contains(down.position) }
                        if (hit != null) {
                            // a finger that moves over a picture scrolls the note, as anywhere else: only a tap is the picture's
                            var tapped = false
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                if ((c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                                if (!c.pressed) { c.consume(); tapped = true; break }
                            }
                            if (!tapped) return@awaitEachGesture
                            val hitId = hit.item.substringBefore('|')
                            if (picOn == hitId) picFull = hitId else picOnNow.value = hitId
                            return@awaitEachGesture
                        }
                        val up = waitForUpOrCancellation(PointerEventPass.Initial)
                        if (up == null || (up.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                        picOnNow.value = null
                        // a tap in a row of pictures, past its last picture: the cursor goes right after that picture, in the
                        // row (Android would put it on the next line, where the row's line break ends)
                        val l = layout ?: return@awaitEachGesture
                        if (pl == null) return@awaitEachGesture
                        val y = up.position.y + scroll.value
                        val x = up.position.x + (if (wrap) 0 else hScroll.value)
                        val row = picRows.filter { y >= it.top && y < it.bottom }
                        val last = row.maxByOrNull { it.x } ?: return@awaitEachGesture
                        val pp = last.item.split('|')
                        val right = last.x + pl.widthPx(pp.getOrNull(1)?.toIntOrNull() ?: 0, pp.getOrNull(2)?.toIntOrNull() ?: 0, pp.getOrNull(3)?.toIntOrNull() ?: 0)
                        if (x <= right) return@awaitEachGesture
                        val ann = l.layoutInput.text.getStringAnnotations(Marks.PIC, 0, l.layoutInput.text.length).firstOrNull { it.item == last.item } ?: return@awaitEachGesture
                        val (_, map) = Marks.render(body.text, spaced = true)
                        // right after the picture's tag in the note: its start is the offset that maps to its first block
                        var tagAt = -1
                        for (k in map.indices) if (map[k] == ann.start && body.text.startsWith("<img", k, ignoreCase = true)) { tagAt = k; break }
                        val close = if (tagAt < 0) -1 else body.text.indexOf('>', tagAt)
                        if (close < 0) return@awaitEachGesture
                        val at = close + 1
                        up.consume()
                        body = body.copy(selection = TextRange(at))
                        runCatching { focus.requestFocus() }
                        keyboard?.show()
                    }
                }) {
                if (body.text.isEmpty()) Text(stringResource(R.string.text_hint), style = mono.copy(color = p.muted))
                val system = androidx.compose.ui.platform.LocalClipboardManager.current
                val clipboard = remember(system) {
                    PlainClipboard(system, context) { ids -> picScope.launch { ids.forEach { com.opensolr.notes.data.Pics.hold(context, vm.api, vm.prefs.indexName, it) } } }
                }
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalClipboardManager provides clipboard) {
                BasicTextField(
                    value = body, onValueChange = { edit(it) },
                    textStyle = mono, cursorBrush = if (cursorInPicRow) SolidColor(androidx.compose.ui.graphics.Color.Transparent) else SolidColor(p.accent),
                    visualTransformation = transform,
                    onTextLayout = { layout = it },
                    keyboardOptions = textKeyboard(false),
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll)
                        // word wrap off: lines run on and the field scrolls sideways
                        .then(if (wrap) Modifier else Modifier.horizontalScroll(hScroll))
                        // the grips of the checklist lines stand at the right edge: the text stops before them
                        .padding(end = if (hasBoxes) 34.dp else 0.dp)
                        .focusRequester(focus)
                        // a checklist box held, then dragged: its line moves up or down, to the gap the finger is nearest to
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                heldFinger[0] = -1L
                                val l = layout ?: return@awaitEachGesture
                                val tagAt = boxUnder(down.position)?.tag ?: return@awaitEachGesture
                                // the field never sees this finger: no cursor, no selection under a held box
                                down.consume()
                                val left = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (c.changedToUpIgnoreConsumed() || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                                    }
                                    true
                                }
                                if (left != null) return@awaitEachGesture
                                val text = body.text
                                val from = beginDrag(tagAt, l, down.position.y - scroll.value)
                                heldFinger[0] = down.id.value
                                var done = false
                                try {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        c.consume()
                                        if (c.changedToUpIgnoreConsumed()) { done = true; break }
                                        dragViewY = c.position.y - scroll.value
                                        val next = dropFor(c.position.y)
                                        if (next != dropAt) { dropAt = next; com.opensolr.notes.ui.Haptics.tick(view, false) }
                                    }
                                    if (done) dropDrag(from, text)
                                } finally {
                                    dragLine = -1; dropAt = -1
                                }
                            }
                        }
                        // double tap selects the word, triple tap the paragraph; seen after the field placed its cursor
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                                val count = multiTap.tap(down.position, down.uptimeMillis, viewConfiguration.doubleTapTimeoutMillis, viewConfiguration.touchSlop * 2)
                                var up: PointerInputChange? = null
                                while (up == null) {
                                    val ev = awaitPointerEvent(PointerEventPass.Final)
                                    val c = ev.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                    if (c.positionChanged() && (c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
                                    if (c.changedToUpIgnoreConsumed()) up = c
                                }
                                if (heldFinger[0] == down.id.value) return@awaitEachGesture
                                if (count < 2) {
                                    // a tap on a checklist box ticks or unticks it
                                    val l = layout ?: return@awaitEachGesture
                                    val shownNow = l.layoutInput.text
                                    val at = l.getOffsetForPosition(down.position)
                                    val slack = 10.dp.toPx()
                                    // a tap on a link offers to open it
                                    tapLink = listOf(at, at - 1).filter { it in 0 until shownNow.length }.firstNotNullOfOrNull { k ->
                                        val r = l.getBoundingBox(k)
                                        if (down.position.x !in (r.left - slack)..(r.right + slack) || down.position.y !in r.top..r.bottom) return@firstNotNullOfOrNull null
                                        shownNow.getStringAnnotations("url", k, k + 1).firstOrNull()?.item?.let { url ->
                                            url to androidx.compose.ui.unit.IntOffset(
                                                down.position.x.toInt(),
                                                l.getLineBottom(l.getLineForOffset(k)).toInt(),
                                            )
                                        }
                                    }
                                    val hit = boxUnder(down.position) ?: return@awaitEachGesture
                                    tapLink = null
                                    val ticking = !hit.on
                                    // a box changed a moment ago moves its line first
                                    var tagAt = hit.tag
                                    settleNow()?.let { m -> tagAt = m(tagAt) }
                                    // ticked: the item's place in its list is kept in its tag; unticked: it goes back there
                                    val place = if (ticking) com.opensolr.notes.ui.Checklist.indexInList(body.text, tagAt) else com.opensolr.notes.ui.Checklist.keptAt(body.text, tagAt)
                                    val toggled = com.opensolr.notes.ui.Checklist.toggleAt(body, tagAt, if (ticking) place else null) ?: return@awaitEachGesture
                                    com.opensolr.notes.ui.Haptics.toggle(view, ticking)
                                    remember(body, coalesce = false)
                                    body = toggled
                                    boxAnim = tagAt
                                    settling[0] = Settle(toggled.text, tagAt, ticking, place)
                                    boxScope.launch {
                                        boxTick.snapTo(0f)
                                        boxTick.animateTo(1f, androidx.compose.animation.core.tween(if (ticking) BOX_TICK_MS else BOX_UNTICK_MS, easing = androidx.compose.animation.core.LinearEasing))
                                        // once it is drawn, the line goes to the end of its list (ticked) or back to its place (unticked)
                                        settleNow()
                                    }
                                    return@awaitEachGesture
                                }
                                val l = layout ?: return@awaitEachGesture
                                val (shown, map) = Marks.render(body.text, spaced = true)
                                val at = l.getOffsetForPosition(down.position).coerceIn(0, shown.length)
                                val word = l.getWordBoundary(at)
                                // the paragraph: the text between the surrounding line breaks
                                val ps = shown.text.lastIndexOf('\n', at - 1) + 1
                                val pe = shown.text.indexOf('\n', at).let { if (it < 0) shown.length else it }
                                val range = if (count == 2 && word.end > word.start) word else TextRange(ps, pe)
                                val s0 = Marks.toOriginal(map, range.start); val e0 = Marks.toOriginal(map, range.end)
                                if (e0 > s0) body = body.copy(selection = TextRange(s0, e0))
                            }
                        },
                )
                }
                // the checklist boxes: a tinted box framed in the accent; ticked, filled with a white tick
                if (hasBoxes) androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                    val dx = if (wrap) 0f else hScroll.value.toFloat()
                    val dy = scroll.value.toFloat()
                    val t = boxTick.value
                    for (bm in boxMarks.value) {
                        val r = bm.box.translate(-dx, -dy)
                        if (r.bottom < -r.height || r.top > size.height + r.height) continue
                        val side = r.width
                        val anim = bm.tag == boxAnim && t < 1f
                        // how far the change is drawn: a ticked box is drawn in its first stretch, then holds before its line moves
                        val k = if (!anim) 1f else if (bm.on) (t / BOX_DRAWN).coerceAtMost(1f) else t
                        val pop = if (anim) 1f + (if (bm.on) 0.2f else -0.12f) * kotlin.math.sin(Math.PI.toFloat() * k) else 1f
                        val sz = side * pop
                        val c = r.center
                        val line = side * 0.1f
                        fun corner(w: Float) = CornerRadius(w * 0.22f)
                        fun square(w: Float) = Offset(c.x - w / 2f, c.y - w / 2f)
                        drawRoundRect(p.accent.copy(alpha = 0.14f), square(sz), Size(sz, sz), corner(sz))
                        // the fill grows from the middle as it is ticked, and shrinks back as it is unticked
                        val full = if (bm.on) k else 1f - k
                        if (full > 0f) {
                            val f = sz * (0.3f + 0.7f * full)
                            drawRoundRect(p.accent.copy(alpha = 0.4f + 0.6f * full), square(f), Size(f, f), corner(f))
                        }
                        drawRoundRect(p.accent, square(sz - line), Size(sz - line, sz - line), corner(sz), style = Stroke(line))
                        // a ring that spreads from the box and fades as it is ticked
                        if (anim && bm.on && k < 1f) {
                            val g = sz * (1f + 0.9f * k)
                            drawRoundRect(p.accent.copy(alpha = 0.55f * (1f - k)), square(g), Size(g, g), corner(g), style = Stroke(line * 0.8f))
                        }
                        // the tick, drawn from its short stroke to the end of the long one
                        val drawn = if (bm.on) ((k - 0.3f) / 0.7f).coerceIn(0f, 1f) else 0f
                        if (drawn > 0f) {
                            val o = square(sz)
                            val tick = androidx.compose.ui.graphics.Path().apply {
                                moveTo(o.x + sz * 0.23f, o.y + sz * 0.53f)
                                lineTo(o.x + sz * 0.42f, o.y + sz * 0.72f)
                                lineTo(o.x + sz * 0.78f, o.y + sz * 0.31f)
                            }
                            val part = if (drawn >= 1f) tick else androidx.compose.ui.graphics.Path().also { seg ->
                                val pm = androidx.compose.ui.graphics.PathMeasure()
                                pm.setPath(tick, false)
                                pm.getSegment(0f, pm.length * drawn, seg, true)
                            }
                            drawPath(part, p.onAccent, style = Stroke(sz * 0.12f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                        }
                    }
                }
                // a grip at the far right of every checklist line: a finger on it carries the line up or down at once
                if (hasBoxes) Own { Box(
                    Modifier.align(Alignment.TopEnd).width(40.dp).fillMaxSize().pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val l = layout ?: return@awaitEachGesture
                            val y = down.position.y + scroll.value
                            val row = boxMarksNow.value.value.firstOrNull { y >= it.top && y < it.bottom } ?: return@awaitEachGesture
                            down.consume()
                            val text = body.text
                            val from = beginDrag(row.tag, l, down.position.y)
                            var done = false
                            try {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    c.consume()
                                    if (c.changedToUpIgnoreConsumed()) { done = true; break }
                                    dragViewY = c.position.y
                                    val next = dropFor(c.position.y + scroll.value)
                                    if (next != dropAt) { dropAt = next; com.opensolr.notes.ui.Haptics.tick(view, false) }
                                }
                                if (done) dropDrag(from, text)
                            } finally {
                                dragLine = -1; dropAt = -1
                            }
                        }
                    }
                ) {
                    val grip = with(androidx.compose.ui.platform.LocalDensity.current) { 22.dp.toPx() }
                    // level with the line's box; only a grip coming into view or leaving it is worked out again as the note scrolls; the rest just move
                    fun level(b: BoxMark) = b.box.center.y - grip / 2f
                    val inView by remember(boxMarks, grip) {
                        derivedStateOf { boxMarks.value.filter { val y = level(it); y - scroll.value > -grip && y - scroll.value < viewportH } }
                    }
                    inView.forEach { b ->
                        androidx.compose.runtime.key(b.nth) {
                            val y = level(b)
                            androidx.compose.material3.Icon(
                                painterResource(R.drawable.ic_drag), contentDescription = stringResource(R.string.move_line), tint = p.muted,
                                modifier = Modifier.align(Alignment.TopEnd).offset { androidx.compose.ui.unit.IntOffset(0, (y - scroll.value).toInt()) }.size(22.dp),
                            )
                        }
                    }
                } }
                // the note's pictures, each where its place in the line is (the line as tall as its tallest picture); a tap goes through to the text
                picLayout?.let { pl -> Own {
                    fun sizeOf(r: PicRow): Pair<Float, Float> {
                        val parts = r.item.split('|')
                        val pw = parts.getOrNull(1)?.toIntOrNull() ?: 0; val ph = parts.getOrNull(2)?.toIntOrNull() ?: 0; val psz = parts.getOrNull(3)?.toIntOrNull() ?: 0
                        val wPx = if (picOn == parts[0] && picDrag != null) picDrag!! else pl.widthPx(pw, ph, psz)
                        return wPx to (if (pw > 0 && ph > 0) wPx * ph / pw else wPx * 0.75f)
                    }
                    // only a picture coming into view or leaving it is worked out again as the note scrolls; the rest just move
                    val inView by remember(picRows, pl, viewportH) {
                        derivedStateOf { picRows.filter { r -> val y = r.top - scroll.value; y + sizeOf(r).second > 0 && y < viewportH } }
                    }
                    inView.forEach { r ->
                        // the same picture while the note changes around it: moved or made larger it stays on screen, never read again from the start
                        val id = r.item.substringBefore('|')
                        androidx.compose.runtime.key(id, r.nth) {
                        val (wPx, hPx) = sizeOf(r)
                        val on = picOn == id
                            val m = Modifier.offset { androidx.compose.ui.unit.IntOffset((r.x - (if (wrap) 0 else hScroll.value)).toInt(), (r.top - scroll.value).toInt()) }
                                // its own size even when taller than the view (size() would squeeze it into the view)
                                .wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(with(dens) { wPx.toDp() }, with(dens) { hPx.toDp() })
                            com.opensolr.notes.ui.NotePic(vm, id, wPx, shownPics, m)
                            // inside the selection: the selection's tint over it, as over text
                            val at = picAt[r.item]
                            if (at != null && picSel.first <= at && at < picSel.second) Box(m.background(p.accent.copy(alpha = 0.35f)))
                            if (on) {
                                Box(m.border(2.dp, p.accent))
                                // the corner to drag: its width as a share of the text's, its proportions kept
                                val handle = with(dens) { 22.dp.toPx() }
                                Box(
                                    Modifier.offset { androidx.compose.ui.unit.IntOffset((r.x - (if (wrap) 0 else hScroll.value) + wPx - handle / 2).toInt(), (r.top - scroll.value - handle / 2).toInt()) }
                                        .size(22.dp).background(p.accent).border(2.dp, androidx.compose.ui.graphics.Color.White)
                                )
                            }
                        }
                    }
                } }
                cursorRect?.let { r -> Own {
                    val lineH = with(dens) { (mono.fontSize.toPx() * 1.6f) }
                    val inView by remember(r, viewportH, lineH) { derivedStateOf { val y = r.bottom - lineH - scroll.value; y + lineH > 0 && y < viewportH } }
                    if (inView) Box(
                        Modifier.offset { androidx.compose.ui.unit.IntOffset((r.left - (if (wrap) 0 else hScroll.value)).toInt(), (r.bottom - lineH - scroll.value).toInt()) }
                            .requiredSize(2.dp, with(dens) { lineH.toDp() }).background(p.accent)
                    )
                } }
                Own { if (dragLine >= 0 && dragLine + 1 < dragTops.size) {
                    val top = dragTops[dragLine] - scroll.value
                    val tall = dragTops[dragLine + 1] - dragTops[dragLine]
                    if (top + tall > 0 && top < viewportH) Box(
                        Modifier.offset { androidx.compose.ui.unit.IntOffset(0, top.toInt()) }.fillMaxWidth()
                            .height(with(androidx.compose.ui.platform.LocalDensity.current) { tall.toDp() }).background(p.accent.copy(alpha = 0.16f))
                    )
                    if (dropAt in dragTops.indices && dropAt != dragLine && dropAt != dragLine + 1) {
                        val y = dragTops[dropAt] - scroll.value
                        if (y >= 0 && y <= viewportH) Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(0, y.toInt() - 2) }.fillMaxWidth().height(3.dp).background(p.accent))
                    }
                } }
                // the menu follows the line as the note scrolls (the keyboard coming up scrolls it), and hides while that line is out of view
                tapLink?.let { (url, at) -> Own {
                    val inView by remember(at, viewportH) { derivedStateOf { at.y - scroll.value in 0..viewportH } }
                    if (inView) Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(at.x - (if (wrap) 0 else hScroll.value), at.y - scroll.value) }.size(0.dp)) {
                        DropdownMenu(
                            expanded = true, onDismissRequest = { tapLink = null },
                            properties = androidx.compose.ui.window.PopupProperties(focusable = false),
                            containerColor = p.paper, modifier = Modifier.border(1.dp, p.hairline),
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.open_link), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = p.accent) },
                                onClick = {
                                    tapLink = null
                                    Outside.web(context, url)
                                },
                            )
                        }
                    }
                } }
            }
            Hairline()
            if (existing != null) {
                Text(stringResource(R.string.created_on, fmtDate(existing.createdAt)), style = MaterialTheme.typography.labelSmall, color = p.muted, modifier = Modifier.readable().fillMaxWidth().padding(12.dp))
            }
        }
    }
    if (linkOpen) {
        val pal = LocalPalette.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { linkOpen = false },
            title = { Text(stringResource(R.string.link)) },
            text = {
                Column {
                    Text(stringResource(R.string.link_text), style = MaterialTheme.typography.labelMedium, color = pal.muted)
                    Spacer(Modifier.height(4.dp))
                    Field(value = linkText, onChange = { linkText = it }, hint = stringResource(R.string.link_text), modifier = Modifier.fillMaxWidth().border(1.dp, pal.hairline))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.link_url), style = MaterialTheme.typography.labelMedium, color = pal.muted)
                    Spacer(Modifier.height(4.dp))
                    Field(value = linkUrl, onChange = { linkUrl = it }, hint = stringResource(R.string.link_hint), modifier = Modifier.fillMaxWidth().border(1.dp, pal.hairline))
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.link_opens), style = MaterialTheme.typography.bodySmall, color = pal.muted)
                    val existingLink = linkDialog
                    if (existingLink != null) {
                        Spacer(Modifier.height(12.dp))
                        Row {
                            if (existingLink.url.isNotEmpty()) {
                                DialogButton(stringResource(R.string.open_link), {
                                    linkOpen = false
                                    Outside.web(context, existingLink.url)
                                })
                                Spacer(Modifier.width(8.dp))
                            }
                            DialogButton(stringResource(R.string.remove_link), { removeLink() })
                        }
                    }
                }
            },
            confirmButton = { DialogButton(stringResource(R.string.apply), { applyLink() }, accent = true, heavy = true, enabled = linkUrl.isNotBlank()) },
            dismissButton = { DialogButton(stringResource(R.string.cancel), { linkOpen = false }) },
            containerColor = pal.paper, titleContentColor = pal.ink, textContentColor = pal.muted,
        )
    }
    if (findHelp) FindHelpDialog { findHelp = false }
    if (picChoose) {
        val pal = LocalPalette.current
        // where the picture comes from: one full-width button each, Cancel alone at the bottom
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { picChoose = false },
            title = { Text(stringResource(R.string.picture)) },
            text = {
                Column {
                    Text(stringResource(R.string.picture_from), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = pal.muted)
                    Spacer(Modifier.height(16.dp))
                    com.opensolr.notes.ui.Dock(Modifier.fillMaxWidth(), fill = true) {
                        listOf(
                            stringResource(R.string.gallery) to {
                                picChoose = false
                                Outside.pick(context, pickPic, androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            stringResource(R.string.camera) to { picChoose = false; runCatching { takePic.launch(camUri) }.onFailure { picFailed = true } },
                        ).forEach { (label, go) ->
                            val press = com.opensolr.notes.ui.rememberPress()
                            Box(
                                Modifier.heightIn(min = 48.dp).tile(press) { com.opensolr.notes.ui.Haptics.tap(view); go() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = press.tint(pal.ink))
                            }
                        }
                    }
                }
            },
            confirmButton = { DialogButton(stringResource(R.string.cancel), { picChoose = false }) },
            containerColor = pal.paper, titleContentColor = pal.ink, textContentColor = pal.muted,
        )
    }
    picFull?.let { id -> com.opensolr.notes.ui.PicViewer(vm, id) { picFull = null } }
    cropBitmap?.let { b ->
        com.opensolr.notes.ui.PicCropDialog(b, onInsert = { crop -> cropBitmap = null; insertPic(b, crop) }, onCancel = { cropBitmap = null; camFile.delete() })
    }
    if (picFailed) {
        val pal = LocalPalette.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { picFailed = false },
            title = { Text(stringResource(R.string.picture)) },
            text = { Text(stringResource(R.string.picture_failed)) },
            confirmButton = { DialogButton(stringResource(R.string.ok), { picFailed = false }, accent = true) },
            containerColor = pal.paper, titleContentColor = pal.ink, textContentColor = pal.muted,
        )
    }
    // the note as it is on screen now, saved or not
    if (sharing) com.opensolr.notes.ui.ShareDialog(notes = {
        listOf(com.opensolr.notes.data.Note(existing?.id ?: "", title.trim(), body.text, category, existing?.createdAt ?: System.currentTimeMillis(), System.currentTimeMillis(), false, false))
    }, onDismiss = { sharing = false }, onLink = existing?.let { { sharing = false; linking = true } })
    if (linking && existing != null) com.opensolr.notes.ui.NoteLinkDialog(vm, existing.id) { linking = false }
    if (confirmDelete && existing != null) {
        ConfirmDialog(
            title = stringResource(R.string.delete_note_q), text = stringResource(R.string.delete_note_text), action = stringResource(R.string.delete),
            onDismiss = { confirmDelete = false },
            onConfirm = { confirmDelete = false; vm.delete(existing.id) },
        )
    }
}

/**
 * The note's clipboard: what is copied or cut goes out as the note reads (no tags: lines, bullets, ☐ / ☑),
 * and plain text pasted in gets its checklist boxes back.
 */
private class PlainClipboard(
    private val system: androidx.compose.ui.platform.ClipboardManager,
    context: android.content.Context,
    private val onPics: (List<String>) -> Unit,
) : androidx.compose.ui.platform.ClipboardManager by system {
    private val os = context.getSystemService(android.content.ClipboardManager::class.java)
    // other apps get the note as it reads; Notes itself gets it with its tags, pictures included, as it was
    override fun setText(annotatedString: androidx.compose.ui.text.AnnotatedString) {
        val raw = annotatedString.text
        val plain = Marks.render(raw).first.text.replace('\u00A0', ' ').replace(Marks.PIC_RUN, "[image]")
        if (os == null) { system.setText(androidx.compose.ui.text.AnnotatedString(plain)); return }
        os.setPrimaryClip(android.content.ClipData.newHtmlText(LABEL, plain, raw))
    }
    override fun getText(): androidx.compose.ui.text.AnnotatedString? {
        val clip = os?.primaryClip
        if (clip != null && clip.description?.label == LABEL && clip.itemCount > 0) {
            val raw = clip.getItemAt(0).htmlText
            if (raw != null) {
                // a picture of a note pasted here goes to Opensolr again with this note's save
                com.opensolr.notes.data.Pics.idsIn(raw).takeIf { it.isNotEmpty() }?.let(onPics)
                return androidx.compose.ui.text.AnnotatedString(raw)
            }
        }
        return system.getText()?.let { androidx.compose.ui.text.AnnotatedString(com.opensolr.notes.ui.Checklist.fromPlain(it.text)) }
    }
    companion object { const val LABEL = "opensolr-notes" }
}

/** How wide the text of the last open note was, in pixels, and the density and letter size that was at. */
private class LastWidth(val density: Float, val fontScale: Float, val px: Int)
private var lastWidth: LastWidth? = null

/** A part of the screen of its own: what it reads while the note scrolls draws only it again, never the text field beside it. */
@Composable
private fun Own(content: @Composable () -> Unit) = content()

/** Counts taps that land close together in space and time: 1, 2, 3… */
private class MultiTap {
    private var count = 0
    private var at = androidx.compose.ui.geometry.Offset.Zero
    private var time = 0L
    fun tap(pos: androidx.compose.ui.geometry.Offset, now: Long, timeout: Long, slop: Float): Int {
        count = if (now - time <= timeout && (pos - at).getDistance() <= slop) count + 1 else 1
        at = pos; time = now
        return count
    }
}

/** The window's width from which the 13 buttons of 44dp fit in one row, with the screen's own margins. */
private val FORMAT_WIDE = 680.dp

/** Two layouts are the same when their lines are the same ones, whatever the height of the box they are in. */
private val SAME_LINES = object : androidx.compose.runtime.SnapshotMutationPolicy<TextLayoutResult?> {
    override fun equivalent(a: TextLayoutResult?, b: TextLayoutResult?): Boolean = a?.multiParagraph === b?.multiParagraph
}

/** The keyboard as the cursor's line last saw it: its height, and whether the line still has room kept under it. */
private class CameUp(var ime: Int, var cursor: TextRange, var room: Boolean = false)

/** B, I, U, the link, the picture, the checklist and the word-wrap switch, then undo, redo, cut, copy, paste and delete: one row where all fit, else two full ones. */
@Composable
private fun FormatRow(on: Set<String>, onTag: (String) -> Unit, onChecklist: () -> Unit, onLink: () -> Unit, onPicture: () -> Unit, picked: Boolean, onCut: () -> Unit, onCopy: () -> Unit, onPaste: () -> Unit, onDelete: () -> Unit, wrap: Boolean, onWrap: () -> Unit, canUndo: Boolean, canRedo: Boolean, onUndo: () -> Unit, onRedo: () -> Unit) {
    val p = LocalPalette.current
    val view = androidx.compose.ui.platform.LocalView.current
    @Composable fun IconBox(icon: Int, enabled: Boolean, on: Boolean = false, onClick: () -> Unit) {
        val press = com.opensolr.notes.ui.rememberPress()
        Box(
            Modifier.padding(2.dp).size(40.dp, 36.dp).tile(press, enabled, rim = if (on) p.accent else null) { com.opensolr.notes.ui.Haptics.tap(view); onClick() },
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.material3.Icon(painterResource(icon), contentDescription = null, tint = press.tint(if (!enabled) p.muted else if (on) p.accent else p.ink), modifier = Modifier.size(20.dp))
        }
    }
    @Composable fun Marking() {
        listOf("b", "i", "u").forEach { tag ->
            val press = com.opensolr.notes.ui.rememberPress()
            // highlighted while it is on where the cursor is, plain while it is off
            val lit = tag in on
            Box(
                Modifier.padding(2.dp).size(40.dp, 36.dp).tile(press, rim = if (lit) p.accent else null) { com.opensolr.notes.ui.Haptics.tap(view); onTag(tag) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tag.uppercase(), color = press.tint(if (lit) p.accent else p.ink),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (tag == "b") FontWeight.Bold else FontWeight.Medium,
                        fontStyle = if (tag == "i") FontStyle.Italic else FontStyle.Normal,
                        textDecoration = if (tag == "u") TextDecoration.Underline else TextDecoration.None,
                    ),
                )
            }
        }
        IconBox(R.drawable.ic_link, enabled = true, onClick = onLink)
        IconBox(R.drawable.ic_picture, enabled = true, onClick = onPicture)
        IconBox(R.drawable.ic_checklist, enabled = true, onClick = onChecklist)
        IconBox(R.drawable.ic_wrap, enabled = true, on = wrap, onClick = onWrap)
    }
    @Composable fun Editing() {
        IconBox(R.drawable.ic_undo, enabled = canUndo, onClick = onUndo)
        IconBox(R.drawable.ic_redo, enabled = canRedo, onClick = onRedo)
        // Cut, Copy and Delete act on the picture picked by a tap; Paste puts what was cut or copied where the cursor is
        IconBox(R.drawable.ic_cut, enabled = picked, onClick = onCut)
        IconBox(R.drawable.ic_copy, enabled = picked, onClick = onCopy)
        IconBox(R.drawable.ic_paste, enabled = true, onClick = onPaste)
        IconBox(R.drawable.ic_delete, enabled = picked, onClick = onDelete)
    }
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp >= FORMAT_WIDE
    Box(Modifier.fillMaxWidth().background(p.band).readable().padding(horizontal = 12.dp, vertical = 6.dp)) {
        if (wide) com.opensolr.notes.ui.Dock(fill = false) { Marking(); Editing() }
        else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            com.opensolr.notes.ui.Dock(Modifier.fillMaxWidth()) { Marking() }
            com.opensolr.notes.ui.Dock(Modifier.fillMaxWidth()) { Editing() }
        }
    }
}
