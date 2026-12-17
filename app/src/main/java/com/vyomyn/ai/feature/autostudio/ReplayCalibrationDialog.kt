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
internal fun ReplayCalibrationDialog(asset: MediaAssetRef, state: AutoStudioUiState, viewModel: AutoStudioViewModel) {
    val duration = (asset.durationUs - 1).coerceAtLeast(0)
    var scrub by remember(asset.id) { mutableFloatStateOf(.2f) }
    var frameTime by remember(asset.id) { mutableLongStateOf((.2f.toDouble() * duration).toLong()) }
    var loadedAt by remember(asset.id) { mutableLongStateOf(-1L) }
    var bitmap by remember(asset.id) { mutableStateOf<Bitmap?>(null) }
    var previewError by remember(asset.id) { mutableStateOf<String?>(null) }
    var loading by remember(asset.id) { mutableStateOf(true) }
    var retry by remember(asset.id) { mutableIntStateOf(0) }
    var scrubbing by remember(asset.id) { mutableStateOf(false) }
    var selection by remember(asset.id) { mutableStateOf<HudRegion?>(state.replayProfile?.counter ?: REPLAY_COUNTER_FIELD) }
    var nameSelection by remember(asset.id) { mutableStateOf(state.replayProfile?.povRegion) }
    var lockPlayer by remember(asset.id) { mutableStateOf(nameSelection != null || state.calibrationRequiresPov) }
    var selectingName by remember(asset.id) { mutableStateOf(state.calibrationRequiresPov) }
    var navigating by remember(asset.id) { mutableStateOf(true) }
    var viewport by remember(asset.id) { mutableStateOf(calibrationViewport(.5, .5, 1.0)) }
    var selectedSlot by remember(asset.id) {
        mutableIntStateOf(state.replayProfile?.slot ?: (1..2).firstOrNull { slot ->
            state.replayProfiles.none { it.slot == slot }
        } ?: 1)
    }
    var reset by remember { mutableStateOf(false) }

    fun seek(time: Long) {
        frameTime = time.coerceIn(0L, duration)
        scrub = if (duration > 0) (frameTime.toDouble() / duration).toFloat() else 0f
        scrubbing = false
    }

    LaunchedEffect(asset.id, frameTime, retry) {
        val requestedTime = frameTime
        loading = true
        previewError = null
        try {
            val next = viewModel.calibrationPreview(asset, requestedTime)
            bitmap = next
            loadedAt = if (next == null) -1L else requestedTime
            if (next == null) previewError = "No frame available. Choose another moment."
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            bitmap = null
            loadedAt = -1L
            previewError = error.message ?: "Preview unavailable."
        } finally {
            loading = false
        }
    }
    val ready = !loading && !scrubbing && bitmap != null && loadedAt == frameTime
    val active = if (selectingName && lockPlayer) nameSelection else selection
    val zoom = 1.0 / (viewport.right - viewport.left)
    val enabled = !state.calibrating
    val valid = ready && enabled && selection != null && (!lockPlayer || nameSelection != null)
    val fps = asset.frameRate.takeIf { it.isFinite() && it > 0 }?.toDouble() ?: 30.0
    val frameStep = (1_000_000.0 / fps).toLong().coerceAtLeast(1L)
    Dialog(onDismissRequest = { if (enabled) viewModel.closeCalibration() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Calibrate gameplay", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(enabled = enabled, onClick = viewModel::closeCalibration) { Text("Cancel") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !lockPlayer, enabled = enabled && !state.calibrationRequiresPov, onClick = {
                        lockPlayer = false; selectingName = false; navigating = true
                    }, label = { Text("HP / Respawn") })
                    FilterChip(selected = lockPlayer, enabled = enabled, onClick = {
                        lockPlayer = true; selectingName = selection != null; navigating = true
                    }, label = { Text("SnD") })
                }
                if (lockPlayer) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !selectingName, enabled = enabled, onClick = {
                            selectingName = false; navigating = true
                        }, label = { Text(if (selection == null) "1. Counter" else "1. Counter ✓") })
                        FilterChip(selected = selectingName, enabled = enabled, onClick = {
                            selectingName = true; navigating = true
                        }, label = { Text(if (nameSelection == null) "2. Player name" else "2. Player name ✓") })
                    }
                }
                Text(if (selectingName && lockPlayer)
                    "Select your own POV. Box the whole player-name field, excluding the kill icon and counter."
                else "Use the suggested box if it surrounds the counter. Draw over the counter to move the box.",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = navigating, enabled = enabled, onClick = { navigating = true }, label = { Text("Zoom / pan") })
                    FilterChip(selected = !navigating, enabled = enabled, onClick = { navigating = false }, label = { Text("Draw box") })
                    TextButton(enabled = enabled, onClick = {
                        viewport = calibrationViewport(.5, .5, 1.0); navigating = true
                    }) { Text("Fit") }
                }
                Text(if (navigating) "Tap the HUD to magnify, or pinch and drag." else "Drag from one corner to the opposite corner.",
                    style = MaterialTheme.typography.bodySmall)
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    val frame = bitmap
                    if (ready && frame != null) {
                        val ratio = frame.width.toFloat() / frame.height
                        val w = minOf(maxWidth, maxHeight * ratio)
                        RegionPreview(frame, viewport, active, enabled, navigating, Modifier.width(w).height(w / ratio),
                            onViewport = { viewport = it },
                            onMagnify = { viewport = it; navigating = false },
                            onSelect = {
                                if (selectingName && lockPlayer) nameSelection = it else selection = it.counterField()
                            })
                    } else if (loading || scrubbing || loadedAt != frameTime && previewError == null) {
                        CircularProgressIndicator()
                    } else {
                        TextButton(enabled = enabled, onClick = { retry++ }) { Text("Retry preview") }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = enabled && ready, onClick = {
                        viewport = calibrationViewport((viewport.left + viewport.right) / 2,
                            (viewport.top + viewport.bottom) / 2, zoom / 2)
                    }) { Text("−") }
                    Text(String.format(Locale.ROOT, "%.1f×", zoom))
                    TextButton(enabled = enabled && ready, onClick = {
                        viewport = calibrationViewport((viewport.left + viewport.right) / 2,
                            (viewport.top + viewport.bottom) / 2, zoom * 2)
                    }) { Text("+") }
                    TextButton(enabled = enabled && active != null, onClick = {
                        if (selectingName && lockPlayer) nameSelection = null else selection = null
                    }) { Text("Clear box") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = enabled && ready, onClick = { seek(frameTime - frameStep) }) { Text("‹ Frame") }
                    Text(String.format(Locale.ROOT, "%.2f s", (if (scrubbing) scrub.toDouble() * duration else frameTime.toDouble()) / 1_000_000))
                    TextButton(enabled = enabled && ready, onClick = { seek(frameTime + frameStep) }) { Text("Frame ›") }
                }
                Slider(value = scrub, enabled = enabled, onValueChange = { scrub = it; scrubbing = true },
                    onValueChangeFinished = { seek((scrub.toDouble() * duration).toLong()) })
                if (state.replayProfiles.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("HUD slot")
                        for (slot in 1..2) {
                            FilterChip(selected = selectedSlot == slot, enabled = enabled, onClick = { selectedSlot = slot },
                                label = { Text(slot.toString()) })
                        }
                        TextButton(enabled = enabled, onClick = { reset = true }) { Text("Reset") }
                    }
                }
                val message = previewError ?: state.calibrationMessage ?: when {
                    state.calibrating -> "Checking the selected region…"
                    !ready -> "Choose a readable frame."
                    selection == null -> "Draw the kill-counter box."
                    lockPlayer && nameSelection == null -> "Select the player-name box as well."
                    else -> "Ready to validate."
                }
                Text(message, style = MaterialTheme.typography.bodySmall,
                    color = if (previewError != null || state.calibrationMessage != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                Button(enabled = valid, modifier = Modifier.fillMaxWidth(),
                    onClick = { viewModel.confirmCalibration(frameTime, checkNotNull(selection), selectedSlot, nameSelection.takeIf { lockPlayer }) }) {
                    Text(if (state.calibrating) "Validating…" else "Validate and continue")
                }
            }
        }
    }
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("Reset both HUD placements?") },
        text = { Text("You'll need to select the counter again.") },
        confirmButton = { TextButton(onClick = {
            reset = false; selection = null; nameSelection = null; selectingName = false
            navigating = true; viewport = calibrationViewport(.5, .5, 1.0); selectedSlot = 1
            viewModel.resetCalibration()
        }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } }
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
