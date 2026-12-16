package com.opensolr.notes.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.opensolr.notes.R
import com.opensolr.notes.data.Pics
import com.opensolr.notes.ui.theme.LocalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The picture picked or taken, upright (its EXIF turn applied) and at most 2560 px on its long edge; null when it cannot be read. */
fun loadForCrop(context: Context, uri: Uri): Bitmap? = runCatching {
    val cr = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 2560) sample *= 2
    val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
    val turn = cr.openInputStream(uri)?.use {
        when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } ?: 0f
    if (turn == 0f) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(turn) }, true).also { if (it !== bmp) bmp.recycle() }
}.getOrNull()

/**
 * The picture before it goes into the note: drag over it to keep a part (drag a corner to change the part, inside it to
 * move it), then Insert; Whole picture keeps all of it. [onInsert] gets the part in the picture's pixels, null for all of it.
 */
@Composable
fun PicCropDialog(bitmap: Bitmap, onInsert: (android.graphics.Rect?) -> Unit, onCancel: () -> Unit) {
    val p = LocalPalette.current
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    // the part kept, in the picture's own pixels; null = nothing marked yet
    var part by remember(bitmap) { mutableStateOf<Rect?>(null) }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // the dialog's own window over the whole screen, set once; its bars as padding, never under a fixed minimum
        // (a phone that reports 0 for the gesture bar is the real case)
        val dview = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.DisposableEffect(dview) {
            (dview.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
                w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
                if (android.os.Build.VERSION.SDK_INT >= 30) w.attributes = w.attributes.apply { fitInsetsTypes = 0 }
            }
            onDispose { }
        }
        val dd = LocalDensity.current
        // where the window really is: placed under the status bar it reaches past the screen's bottom by that much
        var above by remember { mutableStateOf(0) }
        var past by remember { mutableStateOf(0) }
        androidx.compose.runtime.DisposableEffect(dview) {
            val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
                val at = IntArray(2)
                dview.getLocationOnScreen(at)
                val screenH = if (android.os.Build.VERSION.SDK_INT >= 30) {
                    dview.context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds.height()
                } else {
                    @Suppress("DEPRECATION")
                    android.util.DisplayMetrics().also { dview.display?.getRealMetrics(it) }.heightPixels
                }
                val over = (at[1] + dview.height - screenH).coerceAtLeast(0)
                if (screenH > 0 && (over != past || at[1] != above)) { past = over; above = at[1] }
            }
            dview.viewTreeObserver.addOnGlobalLayoutListener(listener)
            onDispose { dview.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
        }
        val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
        val bars = androidx.compose.foundation.layout.WindowInsets.safeDrawing
        val swipe = androidx.compose.foundation.layout.WindowInsets.mandatorySystemGestures
        // the status bar only where the window is under it; the swipe-up zone at the bottom left free, never less than 28dp
        val top = maxOf(with(dd) { (bars.getTop(dd) - above).coerceAtLeast(0).toDp() }, 24.dp)
        val bottom = maxOf(with(dd) { maxOf(bars.getBottom(dd), swipe.getBottom(dd)).toDp() }, 28.dp) + with(dd) { past.toDp() }
        val left = with(dd) { bars.getLeft(dd, dir).toDp() }
        val right = with(dd) { bars.getRight(dd, dir).toDp() }
        Column(Modifier.fillMaxSize().background(p.paper).padding(start = left, top = top, end = right, bottom = bottom).padding(16.dp)) {
            Text(stringResource(R.string.picture), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = p.ink)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.crop_hint), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.muted)
            Spacer(Modifier.height(12.dp))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).border(1.dp, p.hairline), contentAlignment = Alignment.Center) {
                val density = LocalDensity.current
                val boxW = with(density) { maxWidth.toPx() }
                val boxH = with(density) { maxHeight.toPx() }
                // the picture fitted in the box: its scale and where it starts
                val k = min(boxW / bitmap.width, boxH / bitmap.height)
                val shownW = bitmap.width * k; val shownH = bitmap.height * k
                val ox = (boxW - shownW) / 2f; val oy = (boxH - shownH) / 2f
                val grab = with(density) { 28.dp.toPx() }
                val handle = with(density) { 12.dp.toPx() }
                fun toPic(o: Offset) = Offset(((o.x - ox) / k).coerceIn(0f, bitmap.width.toFloat()), ((o.y - oy) / k).coerceIn(0f, bitmap.height.toFloat()))
                Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize().pointerInput(bitmap) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val r = part
                        val start = toPic(down.position)
                        // which corner, the inside, or a new part
                        var anchor: Offset? = null
                        var moveFrom: Offset? = null
                        if (r != null) {
                            val corners = listOf(r.topLeft to r.bottomRight, Offset(r.right, r.top) to Offset(r.left, r.bottom), Offset(r.left, r.bottom) to Offset(r.right, r.top), r.bottomRight to r.topLeft)
                            corners.firstOrNull { (c, _) -> abs(c.x * k + ox - down.position.x) < grab && abs(c.y * k + oy - down.position.y) < grab }?.let { anchor = it.second }
                            if (anchor == null && r.contains(start)) moveFrom = start
                        }
                        if (anchor == null && moveFrom == null) anchor = start
                        val base = part
                        down.consume()
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            val now = toPic(c.position)
                            val from = moveFrom
                            val a = anchor
                            if (from != null && base != null) {
                                val dx = (now.x - from.x).coerceIn(-base.left, bitmap.width - base.right)
                                val dy = (now.y - from.y).coerceIn(-base.top, bitmap.height - base.bottom)
                                part = base.translate(dx, dy)
                            } else if (a != null) {
                                part = Rect(min(a.x, now.x), min(a.y, now.y), max(a.x, now.x), max(a.y, now.y))
                            }
                            if (c.changedToUpIgnoreConsumed()) break
                        }
                        // a part too small to be meant is no part
                        part?.let { if (it.width * k < grab || it.height * k < grab) part = null }
                    }
                }) {
                    val r = part ?: return@Canvas
                    val s = Rect(ox + r.left * k, oy + r.top * k, ox + r.right * k, oy + r.bottom * k)
                    val dim = Color(0x88111111)
                    drawRect(dim, Offset(ox, oy), Size(shownW, s.top - oy))
                    drawRect(dim, Offset(ox, s.bottom), Size(shownW, oy + shownH - s.bottom))
                    drawRect(dim, Offset(ox, s.top), Size(s.left - ox, s.height))
                    drawRect(dim, Offset(s.right, s.top), Size(ox + shownW - s.right, s.height))
                    drawRect(p.accent, s.topLeft, s.size, style = Stroke(2.dp.toPx()))
                    listOf(s.topLeft, Offset(s.right, s.top), Offset(s.left, s.bottom), s.bottomRight).forEach {
                        drawRect(p.accent, Offset(it.x - handle / 2, it.y - handle / 2), Size(handle, handle))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                DialogButton(stringResource(R.string.cancel), onCancel)
                DialogButton(stringResource(R.string.whole_picture), { onInsert(null) })
                DialogButton(stringResource(R.string.insert), {
                    onInsert(part?.let { android.graphics.Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) })
                }, accent = true)
            }
        }
    }
}

/** A picture of the note at its full size (the 720p kept on Opensolr), over the whole screen: pinch to zoom, drag to move, a tap or Back closes it. */
@Composable
fun PicViewer(vm: AppViewModel, id: String, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, id) { value = Pics.bitmap(context, vm.api, vm.prefs.indexName, id) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val dview = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.DisposableEffect(dview) {
            (dview.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let { w ->
                w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
                if (android.os.Build.VERSION.SDK_INT >= 30) w.attributes = w.attributes.apply { fitInsetsTypes = 0 }
            }
            onDispose { }
        }
        var scale by remember { mutableStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier.fillMaxSize().background(Color(0xF0111111))
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onClose() }, onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f })
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 6f)
                        offset = if (scale == 1f) Offset.Zero else offset + pan
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            bmp?.let { b ->
                Image(b, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp)
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y))
            }
        }
    }
}

/** The first picture of a note, small and square, at the start of its row in the list (nothing while it comes). */
@Composable
fun NoteThumb(vm: AppViewModel, id: String, modifier: Modifier) {
    val p = LocalPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, id) {
        value = Pics.thumb(context, vm.api, vm.prefs.indexName, id)
    }
    val b = bmp
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    if (b != null) {
        Image(b, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.clip(shape).border(1.dp, p.hairline, shape))
    } else {
        Box(modifier.clip(shape).background(p.band).border(1.dp, p.hairline, shape))
    }
}

/** A picture decoded no larger than it was shown: enough for a place up to [upTo] pixels wide. */
class ShownPic(val image: androidx.compose.ui.graphics.ImageBitmap, val upTo: Float)

/** The pictures of the open note as they were last decoded: kept while it is open, in an eighth of the memory at most. */
class ShownPics : android.util.LruCache<String, ShownPic>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
    override fun sizeOf(key: String, value: ShownPic) = value.image.width * value.image.height * 4

    /** The picture for a place [width] pixels wide: from memory, from the phone, or read from Opensolr once; null when it cannot be had now. */
    suspend fun load(c: Context, api: com.opensolr.notes.net.OpensolrApi, index: String, id: String, width: Float): ShownPic? = withContext(Dispatchers.IO) {
        get(id)?.let { if (width <= it.upTo) return@withContext it }
        val f = Pics.file(c, id) ?: Pics.bytes(c, api, index, id)?.let { Pics.file(c, id) } ?: return@withContext null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= max(width, 1f)) s *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap() ?: return@withContext null
        ShownPic(b, if (s == 1) Float.MAX_VALUE else (o.outWidth / s).toFloat()).also { put(id, it) }
    }
}

/** A picture of the note in a place [width] pixels wide, from the phone or from Opensolr; a quiet box while it comes, or when it cannot be had now. */
@Composable
fun NotePic(vm: AppViewModel, id: String, width: Float, kept: ShownPics, modifier: Modifier) {
    val p = LocalPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var pic by remember(id) { mutableStateOf(kept.get(id)) }
    val enough = pic.let { it != null && width <= it.upTo }
    // made larger than the copy in hand is good for, it is read again, and that copy stays until the new one comes
    LaunchedEffect(id, enough, pic) {
        if (!enough) kept.load(context, vm.api, vm.prefs.indexName, id, width)?.let { pic = it }
    }
    val b = pic?.image
    if (b != null) {
        Image(b, contentDescription = null, contentScale = ContentScale.Fit, alignment = Alignment.TopStart, modifier = modifier)
    } else {
        Box(modifier.background(p.band).border(1.dp, p.hairline))
    }
}
