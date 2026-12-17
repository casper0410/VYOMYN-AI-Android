package com.vyomyn.ai.feature.autostudio

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.REPLAY_COUNTER_FIELD
import com.vyomyn.ai.ghost.api.counterField
import java.util.Locale
import kotlinx.coroutines.CancellationException

internal fun calibrationViewport(centerX: Double, centerY: Double, zoom: Double): HudRegion {
    val span = 1.0 / zoom.coerceIn(1.0, 12.0)
    val left = (centerX - span / 2).coerceIn(0.0, 1.0 - span)
    val top = (centerY - span / 2).coerceIn(0.0, 1.0 - span)
    return HudRegion(left, top, (left + span).coerceAtMost(1.0), (top + span).coerceAtMost(1.0))
}

internal fun calibrationRegion(viewport: HudRegion, start: Offset, end: Offset): HudRegion? {
    val left = minOf(start.x, end.x).coerceIn(0f, 1f)
    val top = minOf(start.y, end.y).coerceIn(0f, 1f)
    val right = maxOf(start.x, end.x).coerceIn(0f, 1f)
    val bottom = maxOf(start.y, end.y).coerceIn(0f, 1f)
    if (right - left < .005f || bottom - top < .005f) return null
    val w = viewport.right - viewport.left
    val h = viewport.bottom - viewport.top
    return HudRegion(
        (viewport.left + left * w).coerceIn(0.0, 1.0),
        (viewport.top + top * h).coerceIn(0.0, 1.0),
        (viewport.left + right * w).coerceIn(0.0, 1.0),
        (viewport.top + bottom * h).coerceIn(0.0, 1.0)
    )
}

@Composable
internal fun RegionPreview(bitmap: Bitmap, viewport: HudRegion, region: HudRegion?, enabled: Boolean,
    navigating: Boolean, modifier: Modifier, onViewport: (HudRegion) -> Unit,
    onMagnify: (HudRegion) -> Unit, onSelect: (HudRegion) -> Unit) =
    RegionPreview(bitmap,viewport,region,enabled,navigating,modifier,onViewport,onMagnify,null,onSelect)

/** The original overload remains unchanged for legacy callers. */
@Composable
internal fun RegionPreview(bitmap: Bitmap, viewport: HudRegion, region: HudRegion?, enabled: Boolean,
    navigating: Boolean, modifier: Modifier, onViewport: (HudRegion) -> Unit,
    onMagnify: (HudRegion) -> Unit, onTapPoint: ((Double, Double) -> Unit)?,
    onSelect: (HudRegion) -> Unit) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val crop = viewport.pixels(bitmap.width, bitmap.height)
    val x = crop.left.coerceIn(0, bitmap.width - 1)
    val y = crop.top.coerceIn(0, bitmap.height - 1)
    val right = crop.right.coerceIn(x + 1, bitmap.width)
    val bottom = crop.bottom.coerceIn(y + 1, bitmap.height)
    val actual = HudRegion(x.toDouble() / bitmap.width, y.toDouble() / bitmap.height,
        right.toDouble() / bitmap.width, bottom.toDouble() / bitmap.height)
    var anchor by remember { mutableStateOf<Offset?>(null) }
    var pointer by remember { mutableStateOf<Offset?>(null) }
    val currentViewport by rememberUpdatedState(viewport)
    val changeViewport by rememberUpdatedState(onViewport)
    val magnify by rememberUpdatedState(onMagnify)
    val select by rememberUpdatedState(onSelect)
    val tapPoint by rememberUpdatedState(onTapPoint)
    val gestures = if (navigating) Modifier
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectTapGestures { pos ->
                val v = currentViewport
                val span = v.right - v.left
                val x = v.left + (pos.x / size.width).coerceIn(0f, 1f) * span
                val y = v.top + (pos.y / size.height).coerceIn(0f, 1f) * span
                tapPoint?.invoke(x,y)
                magnify(calibrationViewport(x, y, maxOf(4.0, 1.0 / span)))
            }
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectTransformGestures { centroid, pan, factor, _ ->
                val v = currentViewport
                val span = v.right - v.left
                val nextZoom = (factor / span).coerceIn(1.0, 12.0)
                val nextSpan = 1.0 / nextZoom
                val x = (centroid.x / size.width).coerceIn(0f, 1f)
                val y = (centroid.y / size.height).coerceIn(0f, 1f)
                val cx = v.left + x * span - (x - .5) * nextSpan - pan.x / size.width * span
                val cy = v.top + y * span - (y - .5) * nextSpan - pan.y / size.height * span
                changeViewport(calibrationViewport(cx, cy, nextZoom))
            }
        } else Modifier.pointerInput(enabled, actual) {
            if (!enabled) return@pointerInput
            fun norm(p: Offset) = Offset((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                val start = norm(first.position)
                anchor = start
                pointer = start
                first.consume()
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } > 1) break
                        val change = event.changes.firstOrNull { it.id == first.id } ?: break
                        if (change.isConsumed) break
                        val end = norm(change.position)
                        pointer = end
                        change.consume()
                        if (!change.pressed) {
                            val box=calibrationRegion(actual, start, end)
                            if(box!=null) select(box)
                            else tapPoint?.invoke(actual.left+end.x*(actual.right-actual.left),
                                actual.top+end.y*(actual.bottom-actual.top))
                            break
                        }
                    }
                } finally { anchor = null; pointer = null }
            }
        }
    Canvas(modifier.then(gestures)) {
        drawImage(image, srcOffset = IntOffset(x, y), srcSize = IntSize(right - x, bottom - y),
            dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)))
        val start = anchor
        val end = pointer
        val box = if (!navigating && start != null && end != null) calibrationRegion(actual, start, end) else region
        box?.let {
            val w = actual.right - actual.left
            val h = actual.bottom - actual.top
            val left = ((it.left - actual.left) / w).coerceIn(0.0, 1.0)
            val top = ((it.top - actual.top) / h).coerceIn(0.0, 1.0)
            val r = ((it.right - actual.left) / w).coerceIn(0.0, 1.0)
            val b = ((it.bottom - actual.top) / h).coerceIn(0.0, 1.0)
            if (r > left && b > top) {
                val pos = Offset((left * size.width).toFloat(), (top * size.height).toFloat())
                val extent = Size(((r - left) * size.width).toFloat(), ((b - top) * size.height).toFloat())
                drawRect(Color.Black, pos, extent, style = Stroke(3.dp.toPx()))
                drawRect(Color.Yellow, pos, extent, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}
