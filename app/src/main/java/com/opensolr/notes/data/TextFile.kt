package com.opensolr.notes.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** A text file opened from another app: read as it is, written back in the same encoding, line endings and byte order mark. */
object TextFile {
    /** Larger files are not opened: the editor lays out the whole text at every keystroke. */
    const val MAX_BYTES = 4 * 1024 * 1024

    class Loaded(val text: String, val charset: Charset, val bom: ByteArray, val crlf: Boolean)

    sealed class Read {
        class Ok(val file: Loaded) : Read()
        object NotText : Read()
        object TooLarge : Read()
        class Failed(val reason: String) : Read()
    }

    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val UTF16LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private val UTF16BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

    fun read(cr: ContentResolver, uri: Uri): Read = try {
        val bytes = cr.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BYTES) break
            }
            out.toByteArray()
        }
        when {
            bytes == null -> Read.Failed("")
            bytes.size > MAX_BYTES -> Read.TooLarge
            else -> decode(bytes)?.let { Read.Ok(it) } ?: Read.NotText
        }
    } catch (e: Exception) {
        Read.Failed(e.message.orEmpty())
    }

    /** Text typed or shared as text, written as UTF-8 with Unix line endings when it is saved. */
    fun of(text: String) = Loaded(text.replace("\r\n", "\n"), Charsets.UTF_8, ByteArray(0), false)

    private fun decode(bytes: ByteArray): Loaded? {
        val (charset, bom) = when {
            bytes.startsWith(UTF8_BOM) -> Charsets.UTF_8 to UTF8_BOM
            bytes.startsWith(UTF16LE_BOM) -> Charsets.UTF_16LE to UTF16LE_BOM
            bytes.startsWith(UTF16BE_BOM) -> Charsets.UTF_16BE to UTF16BE_BOM
            // a zero byte in a file without a UTF-16 mark: not text
            bytes.contains(0.toByte()) -> return null
            strictUtf8(bytes) -> Charsets.UTF_8 to ByteArray(0)
            else -> Charset.forName("windows-1252") to ByteArray(0)
        }
        val raw = String(bytes, bom.size, bytes.size - bom.size, charset)
        // many control characters other than tab, line breaks, form feed and escape (colours in logs): a binary file
        val odd = raw.count { it < ' ' && it != '\t' && it != '\n' && it != '\r' && it != '\u000C' && it != '\u001B' }
        if (odd > maxOf(8, raw.length / 100)) return null
        val crlf = raw.contains("\r\n")
        return Loaded(if (crlf) raw.replace("\r\n", "\n") else raw, charset, bom, crlf)
    }

    private fun strictUtf8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
        true
    } catch (e: CharacterCodingException) {
        false
    }

    private fun ByteArray.startsWith(p: ByteArray) = size >= p.size && p.indices.all { this[it] == p[it] }

    /** The file's bytes for [text]: its own encoding and line endings; UTF-8 when the text holds what that encoding cannot. */
    fun encode(text: String, file: Loaded): ByteArray {
        val body = if (file.crlf) text.replace("\n", "\r\n") else text
        val keep = file.charset.newEncoder().canEncode(body)
        val charset = if (keep) file.charset else Charsets.UTF_8
        val bom = if (keep) file.bom else ByteArray(0)
        return bom + body.toByteArray(charset)
    }

    /** Writes the whole file; false when the app that gave it allows no writing (then it is saved somewhere else). */
    fun write(cr: ContentResolver, uri: Uri, bytes: ByteArray): Boolean {
        val out = try {
            cr.openOutputStream(uri, "wt")
        } catch (e: SecurityException) {
            null
        } catch (e: java.io.FileNotFoundException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: UnsupportedOperationException) {
            null
        } ?: return false
        out.use { it.write(bytes) }
        return true
    }

    fun name(cr: ContentResolver, uri: Uri): String? = try {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    } catch (e: Exception) {
        null
    } ?: uri.lastPathSegment?.substringAfterLast('/')

    /** The text as a note: it reads exactly as it is, the note's own marks never taken from it. */
    fun asNote(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
