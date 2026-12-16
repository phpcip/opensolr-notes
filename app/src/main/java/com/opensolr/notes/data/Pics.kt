package com.opensolr.notes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.opensolr.notes.net.OpensolrApi
import com.opensolr.notes.net.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom

/**
 * The pictures of the notes: <img src="pic:<id>" width="w" height="h"> in a note's text, the JPEG kept on Opensolr with
 * the index's pictures. On the phone: pics-pending/ holds the ones not sent yet (sent before the notes, at every sync),
 * pics/ the ones Opensolr has, read again from Opensolr when missing.
 */
object Pics {
    val ID = Regex("^[a-f0-9]{32}$")
    private val inText = Regex("""<img\b[^>]*\bsrc\s*=\s*["']pic:([a-f0-9]{32})["']""", RegexOption.IGNORE_CASE)
    private val sendLock = Mutex()
    /** Small copies made or read from Opensolr at the same time; the rest wait, and those that scrolled away never start. */
    private val few = Semaphore(4)
    private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun idsIn(text: String): List<String> = inText.findAll(text).map { it.groupValues[1] }.distinct().toList()

    fun newId(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun kept(c: Context) = File(c.filesDir, "pics").apply { mkdirs() }
    private fun pending(c: Context) = File(c.filesDir, "pics-pending").apply { mkdirs() }

    fun file(c: Context, id: String): File? = listOf(File(kept(c), "$id.jpg"), File(pending(c), "$id.jpg")).firstOrNull { it.isFile }

    /** The part of [src] kept, at most 1280 x 720 (720 x 1280 standing), as JPEG; its width and height. */
    fun jpeg(src: Bitmap, crop: android.graphics.Rect?): Triple<ByteArray, Int, Int> {
        val r = crop ?: android.graphics.Rect(0, 0, src.width, src.height)
        val sw = r.width().coerceAtLeast(1); val sh = r.height().coerceAtLeast(1)
        val k = minOf(1f, (if (sw >= sh) 1280f else 720f) / sw, (if (sw >= sh) 720f else 1280f) / sh)
        val w = (sw * k).toInt().coerceAtLeast(1); val h = (sh * k).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(src, r, android.graphics.Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val bytes = ByteArrayOutputStream().use { o -> out.compress(Bitmap.CompressFormat.JPEG, 85, o); o.toByteArray() }
        out.recycle()
        return Triple(bytes, w, h)
    }

    /** A new picture, kept on the phone until the next sync sends it. */
    fun add(c: Context, id: String, jpeg: ByteArray) {
        val f = File(pending(c), "$id.jpg")
        val tmp = File(pending(c), ".$id.tmp")
        tmp.writeBytes(jpeg)
        tmp.renameTo(f)
    }

    /**
     * The pictures of the notes being saved, sent right before them (only the ones not sent yet, [ids] of those notes);
     * null when all went, else what failed (the notes then wait with them).
     */
    suspend fun send(c: Context, api: OpensolrApi, index: String, ids: Set<String>): String? = sendLock.withLock {
        val files = pending(c).listFiles { f -> f.isFile && f.name.endsWith(".jpg") && f.name.removeSuffix(".jpg") in ids }.orEmpty()
        for (f in files) {
            val id = f.name.removeSuffix(".jpg")
            try {
                api.notesPicUpload(index, id, f.readBytes())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock e.said(c)
            }
            val to = File(kept(c), f.name)
            if (!f.renameTo(to)) { f.copyTo(to, overwrite = true); f.delete() }
        }
        null
    }

    /** The picture to show: from memory, from the phone, or read from Opensolr once; null when it cannot be had now. */
    suspend fun bitmap(c: Context, api: OpensolrApi, index: String, id: String): ImageBitmap? = withContext(Dispatchers.IO) {
        cache.get(id)?.let { return@withContext it }
        var f = file(c, id)
        if (f == null && index.isNotEmpty()) {
            val bytes = runCatching { api.notesPic(index, id) }.getOrNull() ?: return@withContext null
            f = File(kept(c), "$id.jpg")
            val tmp = File(kept(c), ".$id.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(f)
        }
        val b = f?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() ?: return@withContext null
        cache.put(id, b)
        b
    }

    /**
     * The small copy of a picture, for the list of notes: kept on the phone (made from the picture when the phone has
     * it, else read from Opensolr once); null when it cannot be had now.
     */
    suspend fun thumb(c: Context, api: OpensolrApi, index: String, id: String): ImageBitmap? = withContext(Dispatchers.IO) {
        cache.get("t:$id")?.let { return@withContext it }
        val tf = File(kept(c), "$id.t.jpg")
        if (!tf.isFile) few.withPermit {
            if (tf.isFile) return@withPermit
            val full = file(c, id)
            val bytes: ByteArray? = if (full != null) {
                runCatching {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(full.path, o)
                    var s = 1
                    while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 320) s *= 2
                    val b = BitmapFactory.decodeFile(full.path, BitmapFactory.Options().apply { inSampleSize = s })
                    ByteArrayOutputStream().use { out -> b.compress(Bitmap.CompressFormat.JPEG, 80, out); b.recycle(); out.toByteArray() }
                }.getOrNull()
            } else if (index.isNotEmpty()) runCatching { api.notesPic(index, id, thumb = true) }.getOrNull() else null
            if (bytes == null) return@withContext null
            val tmp = File(kept(c), ".$id.t.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(tf)
        }
        val b = BitmapFactory.decodeFile(tf.path)?.asImageBitmap() ?: return@withContext null
        cache.put("t:$id", b)
        b
    }

    /** The JPEG of a picture: from the phone, or read from Opensolr and kept; null when it cannot be had now. */
    suspend fun bytes(c: Context, api: OpensolrApi, index: String, id: String): ByteArray? = withContext(Dispatchers.IO) {
        file(c, id)?.let { return@withContext runCatching { it.readBytes() }.getOrNull() }
        if (index.isEmpty()) return@withContext null
        val b = runCatching { api.notesPic(index, id) }.getOrNull() ?: return@withContext null
        val f = File(kept(c), "$id.jpg")
        val tmp = File(kept(c), ".$id.tmp")
        tmp.writeBytes(b)
        tmp.renameTo(f)
        b
    }

    /**
     * A picture pasted into a note (cut or copied from a note, same id): kept on the phone as not sent, so it goes to
     * Opensolr again with this note's save whatever the note it came from does. Read from Opensolr when the phone has
     * not got it. Never a copy under another id.
     */
    suspend fun hold(c: Context, api: OpensolrApi, index: String, id: String) = withContext(Dispatchers.IO) {
        if (!ID.matches(id) || File(pending(c), "$id.jpg").isFile) return@withContext
        val b = File(kept(c), "$id.jpg").takeIf { it.isFile }?.readBytes()
            ?: (if (index.isEmpty()) null else runCatching { api.notesPic(index, id) }.getOrNull())
            ?: return@withContext
        add(c, id, b)
    }

    /**
     * The pictures no note on this phone shows any more, removed from it. One not sent yet stays a day (it may be in
     * a note being written), then goes too.
     */
    fun prune(c: Context, shown: Set<String>) {
        kept(c).listFiles().orEmpty().forEach { f ->
            // a picture and its small copy (<id>.t.jpg) go together
            val id = f.name.substringBefore('.')
            if (f.name.startsWith(".") || (ID.matches(id) && id !in shown)) { f.delete(); cache.remove(id); cache.remove("t:$id") }
        }
        val dayAgo = System.currentTimeMillis() - 86_400_000L
        pending(c).listFiles().orEmpty().forEach { f ->
            val id = f.name.removeSuffix(".jpg")
            if (f.lastModified() < dayAgo && (f.name.startsWith(".") || id !in shown)) f.delete()
        }
    }

    /** Signed out: the pictures on the phone go with the notes, but those of [held] notes wait with them, to be sent together. */
    fun clear(c: Context, held: Set<String>) {
        for (id in held) {
            val wait = File(pending(c), "$id.jpg")
            if (!wait.isFile) File(kept(c), "$id.jpg").takeIf { it.isFile }?.renameTo(wait)
        }
        kept(c).deleteRecursively()
        pending(c).listFiles().orEmpty().forEach { if (it.name.removeSuffix(".jpg") !in held) it.delete() }
        cache.evictAll()
    }
}
