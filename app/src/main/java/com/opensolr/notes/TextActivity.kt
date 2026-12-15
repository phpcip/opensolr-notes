package com.opensolr.notes

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import com.opensolr.notes.ui.screens.TextScreen
import com.opensolr.notes.ui.theme.OpensolrTheme

/**
 * Opensolr Notes as a notepad: a text file opened or shared from another app, shown and edited as plain text. Nothing
 * goes anywhere unless asked: Save writes the file back, Save to Opensolr Notes keeps it as a note.
 */
class TextActivity : ComponentActivity() {

    /** What was opened: a file, or text shared on its own (then [uri] is null). */
    class Source(val uri: Uri?, val text: String?, val name: String?, val mime: String)

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the system reads what is on screen for its own smart features: refused. It is nobody's business, and it takes
        // more than half of the work of every frame of a scroll
        androidx.compose.ui.contentcapture.ContentCaptureManager.isEnabled = false
        if (android.os.Build.VERSION.SDK_INT >= 29) getSystemService(android.view.contentcapture.ContentCaptureManager::class.java)?.isContentCaptureEnabled = false
        enableEdgeToEdge()
        val source = source(intent)
        if (source == null) { finish(); return }
        setContent { OpensolrTheme { TextScreen(source) { finish() } } }
    }

    private fun source(i: Intent): Source? {
        val mime = i.type?.takeIf { it.startsWith("text/") } ?: "text/plain"
        return when (i.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> i.data?.let { Source(it, null, null, mime) }
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
                val text = i.getStringExtra(Intent.EXTRA_TEXT)
                when {
                    stream != null -> Source(stream, null, null, mime)
                    text != null -> Source(null, text, i.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }, "text/plain")
                    else -> null
                }
            }
            else -> null
        }
    }
}
