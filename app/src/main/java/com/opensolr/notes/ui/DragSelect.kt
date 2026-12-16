package com.opensolr.notes.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Held this long without moving, a note starts a selection. */
private const val SELECT_HOLD_MS = 300L
private val DRAG_EDGE = 72.dp
/** A second of scrolling with the finger at the very edge of the list. */
private val DRAG_SPEED = 875.dp
/** A frame that came later than this many seconds moves the list no further than one that took this long. */
private const val DRAG_FRAME_MAX = 0.05f
/** A long press this close to the right edge belongs to the row's grip (moving the note), not to the selection. */
private val GRIP_WIDTH = 56.dp

/**
 * Long press on a note, then drag without lifting: every note between the first one and the finger is picked (or
 * unpicked, when the first one was picked already), the list scrolling at its top and bottom edges. As in Opensolr Photos.
 * [idAt] = the note id of a list item index, null for items that are not notes.
 */
fun Modifier.dragSelect(
    listState: LazyListState,
    idAt: (Int) -> String?,
    onStart: (String) -> Unit,
    onRange: (List<String>) -> Unit,
    onEnd: () -> Unit,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    // the gesture outlives recompositions: it always asks the list and calls the callbacks of the latest one
    val idNow by rememberUpdatedState(idAt)
    val startNow by rememberUpdatedState(onStart)
    val rangeNow by rememberUpdatedState(onRange)
    val endNow by rememberUpdatedState(onEnd)
    val at = remember { mutableStateOf<Offset?>(null) }
    val edgePx = with(LocalDensity.current) { DRAG_EDGE.toPx() }
    val fullSpeed = with(LocalDensity.current) { DRAG_SPEED.toPx() }
    val gripPx = with(LocalDensity.current) { GRIP_WIDTH.toPx() }

    fun indexAt(point: Offset): Int? {
        val items = listState.layoutInfo.visibleItemsInfo
        if (items.isEmpty()) return null
        items.firstOrNull { point.y >= it.offset && point.y <= it.offset + it.size }?.let { return it.index }
        return items.lastOrNull { it.offset <= point.y }?.index ?: items.first().index
    }

    // pixels a second the list scrolls with the finger at [point]: nothing in the middle, faster the deeper into an edge
    fun edgeSpeed(point: Offset?): Float {
        if (point == null) return 0f
        val height = listState.layoutInfo.viewportSize.height
        return when {
            point.y < edgePx -> -(edgePx - point.y) / edgePx * fullSpeed
            point.y > height - edgePx -> (point.y - (height - edgePx)) / edgePx * fullSpeed
            else -> 0f
        }
    }

    this.pointerInput(listState) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (listState.isScrollInProgress || down.position.x > size.width - gripPx) return@awaitEachGesture
            // lifted or moved before the hold: a tap, a scroll or a swipe, left to the list and its rows
            val left = withTimeoutOrNull(minOf(viewConfiguration.longPressTimeoutMillis, SELECT_HOLD_MS)) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                }
                true
            }
            if (left != null) return@awaitEachGesture
            val startIndex = indexAt(down.position) ?: return@awaitEachGesture
            val startId = idNow(startIndex) ?: return@awaitEachGesture
            at.value = down.position
            startNow(startId)
            var reached = startIndex
            var covered = listOf(startId)

            // the range is put together again only when the finger gets to another row
            fun spread(point: Offset) {
                val here = indexAt(point) ?: return
                if (here == reached) return
                reached = here
                val ids = (minOf(startIndex, here)..maxOf(startIndex, here)).mapNotNull { idNow(it) }
                if (ids != covered) { covered = ids; rangeNow(ids) }
            }

            // one scroll for as long as the finger stays at the edge, moved inside each frame by the time that frame took
            val scrolling = scope.launch {
                while (true) {
                    snapshotFlow { edgeSpeed(at.value) }.first { it != 0f }
                    listState.scroll {
                        var last = 0L
                        var atEdge = true
                        while (atEdge) withFrameNanos { now ->
                            val point = at.value
                            val pace = edgeSpeed(point)
                            atEdge = pace != 0f
                            if (point != null && atEdge && last != 0L) {
                                scrollBy(pace * ((now - last) / 1e9f).coerceAtMost(DRAG_FRAME_MAX))
                                spread(point)
                            }
                            last = now
                        }
                    }
                }
            }
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) break
                    at.value = change.position
                    spread(change.position)
                }
            } finally {
                scrolling.cancel()
                at.value = null
                endNow()
            }
        }
    }
}
