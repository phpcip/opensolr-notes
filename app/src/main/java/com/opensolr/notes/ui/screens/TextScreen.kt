package com.opensolr.notes.ui.screens

import com.opensolr.notes.Outside
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.opensolr.notes.MainActivity
import com.opensolr.notes.R
import com.opensolr.notes.TextActivity
import com.opensolr.notes.data.AppPrefs
import com.opensolr.notes.data.NotesDb
import com.opensolr.notes.data.TextFile
import com.opensolr.notes.index.NoteSync
import com.opensolr.notes.net.SignInRequiredException
import com.opensolr.notes.ui.DialogButton
import com.opensolr.notes.ui.Dock
import com.opensolr.notes.ui.Haptics
import com.opensolr.notes.ui.Hairline
import com.opensolr.notes.ui.IconBtn
import com.opensolr.notes.ui.TopBar
import com.opensolr.notes.ui.rememberPress
import com.opensolr.notes.ui.textKeyboard
import com.opensolr.notes.ui.theme.LocalPalette
import com.opensolr.notes.ui.tile
import com.opensolr.notes.ui.tint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The notepad: the file's text as it is, Save back to the file, Save to Opensolr Notes as a note. */
@Composable
fun TextScreen(source: TextActivity.Source, onClose: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val view = androidx.compose.ui.platform.LocalView.current
    val scope = rememberCoroutineScope()
    val prefs = remember { AppPrefs(context) }
    val untitled = stringResource(R.string.untitled)

    var file by remember { mutableStateOf<TextFile.Loaded?>(null) }
    // why the file is not shown: not text, too large, or it could not be read
    var failure by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf(source.uri) }
    var name by remember { mutableStateOf(source.name ?: untitled) }
    var body by remember { mutableStateOf(TextFieldValue("")) }
    var dirty by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // the note this text was saved as: saving again updates it
    var noteId by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var askLeave by remember { mutableStateOf(false) }
    var leaveAfterSave by remember { mutableStateOf(false) }
    var wrap by remember { mutableStateOf(prefs.wordWrap) }

    val notText = stringResource(R.string.text_not_text)
    val tooLarge = stringResource(R.string.text_too_large, TextFile.MAX_BYTES / (1024 * 1024))
    val cannotOpen = stringResource(R.string.text_cannot_open)
    val saved = stringResource(R.string.text_saved)
    val savedNotes = stringResource(R.string.text_saved_notes)
    val signIn = stringResource(R.string.text_sign_in)
    val saveFailed = stringResource(R.string.text_save_failed)

    LaunchedEffect(source) {
        val uri = source.uri
        if (uri == null) {
            val f = TextFile.of(source.text.orEmpty())
            file = f; body = TextFieldValue(f.text)
            return@LaunchedEffect
        }
        val (read, shownName) = withContext(Dispatchers.IO) { TextFile.read(context.contentResolver, uri) to TextFile.name(context.contentResolver, uri) }
        if (shownName != null) name = shownName
        when (read) {
            is TextFile.Read.Ok -> { file = read.file; body = TextFieldValue(read.file.text) }
            TextFile.Read.NotText -> failure = notText
            TextFile.Read.TooLarge -> failure = tooLarge
            is TextFile.Read.Failed -> failure = if (read.reason.isBlank()) cannotOpen else "$cannotOpen: ${read.reason}"
        }
    }
    LaunchedEffect(info) { if (info != null) { delay(3000); info = null } }

    fun done(ok: Boolean, message: String?) {
        busy = false
        if (ok) { dirty = false; info = saved; error = null; if (leaveAfterSave) onClose() } else { error = message; leaveAfterSave = false }
    }
    fun writeTo(uri: Uri, then: (Boolean) -> Unit) {
        val f = file ?: return
        busy = true
        val text = body.text
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { TextFile.write(context.contentResolver, uri, TextFile.encode(text, f)) } }
            r.onSuccess { then(it) }.onFailure { done(false, it.message?.let { m -> "$saveFailed: $m" } ?: saveFailed) }
        }
    }
    // the app that gave the file allows no writing, or the text came alone: the user picks where it is kept
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(source.mime)) { uri ->
        if (uri == null) { leaveAfterSave = false; return@rememberLauncherForActivityResult }
        writeTo(uri) { ok ->
            if (ok) { target = uri; TextFile.name(context.contentResolver, uri)?.let { name = it } }
            done(ok, saveFailed)
        }
    }
    fun pickPlace(suggested: String) { if (!Outside.pick(context, saveAs, suggested)) leaveAfterSave = false }
    fun save() {
        val uri = target
        if (uri == null) { pickPlace(name.ifBlank { untitled }); return }
        writeTo(uri) { ok -> if (ok) done(true, null) else { busy = false; pickPlace(name) } }
    }
    fun saveToNotes() {
        if (!prefs.signedIn) {
            context.startActivity(Intent(context, MainActivity::class.java))
            error = signIn
            return
        }
        busy = true
        val text = TextFile.asNote(body.text)
        val title = name
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val n = NotesDb(context).save(noteId, title, text, "")
                    n.id to NoteSync(context).push()
                }
            }
            busy = false
            r.onSuccess { (id, problem) ->
                noteId = id
                if (problem == null) { info = savedNotes; error = null } else error = problem
            }.onFailure { error = if (it is SignInRequiredException) signIn else it.message ?: saveFailed }
        }
    }
    fun leave() { if (dirty) askLeave = true else onClose() }

    BackHandler { leave() }
    Box(Modifier.fillMaxSize().background(p.paper).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            TopBar(name, onBack = { leave() }) {
                IconBtn(R.drawable.ic_wrap, { wrap = !wrap; prefs.wordWrap = wrap }, tint = if (wrap) p.accent else null, enabled = file != null)
            }
            if (file != null) {
                Row(Modifier.fillMaxWidth().background(p.band).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Dock(Modifier.fillMaxWidth(), fill = true) {
                        listOf(
                            stringResource(R.string.text_save) to (dirty || target == null) to { save() },
                            stringResource(R.string.text_save_notes) to body.text.isNotBlank() to { saveToNotes() },
                        ).forEach { (labelOn, go) ->
                            val (label, on) = labelOn
                            val press = rememberPress()
                            Box(
                                Modifier.heightIn(min = 44.dp).tile(press, on && !busy) { Haptics.tap(view); go() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = press.tint(if (on && !busy) p.ink else p.muted))
                            }
                        }
                    }
                }
                Hairline()
            }
            val shown = error ?: info ?: failure
            if (shown != null) {
                Text(
                    shown, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                    color = if (error != null || failure != null) p.accent else p.ink,
                    modifier = Modifier.fillMaxWidth().background(p.band).padding(horizontal = 16.dp, vertical = 10.dp),
                )
                Hairline()
            }
            if (file != null) {
                // a monospace face without ligatures: code, columns and indentation read exactly as they were written
                val style = MaterialTheme.typography.bodyMedium.copy(color = p.ink, fontFamily = com.opensolr.notes.ui.theme.NoteMono, fontWeight = FontWeight.Normal, fontFeatureSettings = "calt 0, liga 0", lineHeight = MaterialTheme.typography.bodyMedium.fontSize * 1.6f)
                val scroll = rememberScrollState()
                val hScroll = rememberScrollState()
                BasicTextField(
                    value = body,
                    onValueChange = { if (it.text != body.text) dirty = true; body = it },
                    textStyle = style,
                    cursorBrush = SolidColor(p.accent),
                    keyboardOptions = textKeyboard(false),
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll)
                        .then(if (wrap) Modifier else Modifier.horizontalScroll(hScroll))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        if (busy) com.opensolr.notes.ui.BusyOverlay()
    }
    if (askLeave) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askLeave = false },
            title = { Text(stringResource(R.string.text_unsaved_title)) },
            text = { Text(stringResource(R.string.text_unsaved_body, name), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) },
            confirmButton = {
                Row {
                    DialogButton(stringResource(R.string.cancel), { askLeave = false })
                    DialogButton(stringResource(R.string.text_dont_save), { askLeave = false; onClose() })
                    DialogButton(stringResource(R.string.text_save), { askLeave = false; leaveAfterSave = true; save() }, accent = true)
                }
            },
            containerColor = p.paper, titleContentColor = p.ink, textContentColor = p.muted,
        )
    }
}
