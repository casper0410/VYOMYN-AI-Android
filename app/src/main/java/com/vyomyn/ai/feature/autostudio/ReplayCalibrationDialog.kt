package com.vyomyn.ai.feature.autostudio

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.HudRegion
import java.util.Locale
import kotlinx.coroutines.CancellationException

@Composable
internal fun ReplayCalibrationDialog(asset: MediaAssetRef, state: AutoStudioUiState, viewModel: AutoStudioViewModel) {
    val duration = (asset.durationUs - 1).coerceAtLeast(0)
    var scrub by remember(asset.id) { mutableFloatStateOf(0.2f) }
    var frameTime by remember(asset.id) { mutableLongStateOf((duration * .2).toLong()) }
    var loadedAt by remember(asset.id) { mutableLongStateOf(-1) }
    var bitmap by remember(asset.id) { mutableStateOf<Bitmap?>(null) }
    var previewError by remember(asset.id) { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var selection by remember(asset.id) { mutableStateOf(state.replayProfile?.counter) }
    var nameSelection by remember(asset.id) { mutableStateOf(state.replayProfile?.povRegion) }
    var lockPlayer by remember(asset.id) { mutableStateOf(nameSelection != null) }
    var selectingName by remember(asset.id) { mutableStateOf(false) }
    var zoom by remember(asset.id) { mutableStateOf<HudRegion?>(null) }
    var reset by remember { mutableStateOf(false) }
    var selectedSlot by remember(asset.id) {
        mutableStateOf(state.replayProfile?.slot ?: (1..2).firstOrNull { slot ->
            state.replayProfiles.none { it.slot == slot }
        })
    }

    LaunchedEffect(asset.id, frameTime) {
        loading = true
        previewError = null
        try {
            bitmap = viewModel.calibrationPreview(asset, frameTime)
            loadedAt = frameTime
            if (bitmap == null) previewError = "No frame available. Scrub to another moment."
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            bitmap = null
            previewError = error.message ?: "Preview unavailable."
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = viewModel::closeCalibration,
        title = { Text("Calibrate Match Replay counter") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Scrub to a readable kill counter. Drag a box around the counter and its immediate background.")
                Row { Checkbox(checked = lockPlayer, enabled = !state.calibrating, onCheckedChange = { lockPlayer = it; selectingName = it; zoom = null })
                    Text("SnD: lock target player's POV") }
                if (lockPlayer) {
                    Text("Scrub to YOUR perspective. Box the entire player-name field (including space for longer names), excluding the kill icon and counter. Keep your name visible when saving.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !selectingName, onClick = { selectingName = false; zoom = null }, label = { Text("Counter") })
                        FilterChip(selected = selectingName, onClick = { selectingName = true; zoom = null }, label = { Text("Player name") })
                    }
                }
                val frame = bitmap
                if (frame != null && !loading) {
                    val pixels = zoom?.pixels(frame.width, frame.height)
                    val preview = remember(frame, pixels) {
                        if (pixels == null) frame else Bitmap.createBitmap(frame, pixels.left, pixels.top, pixels.width, pixels.height)
                    }
                    val viewport = if (pixels == null) HudRegion(0.0, 0.0, 1.0, 1.0)
                        else HudRegion(pixels.left.toDouble() / frame.width, pixels.top.toDouble() / frame.height,
                            pixels.right.toDouble() / frame.width, pixels.bottom.toDouble() / frame.height)
                    val activeSelection = if (selectingName && lockPlayer) nameSelection else selection
                    RegionPreview(preview, viewport, activeSelection, !state.calibrating) { if (selectingName && lockPlayer) nameSelection = it else selection = it }
                    TextButton(enabled = (activeSelection != null || zoom != null) && !state.calibrating, onClick = {
                        zoom = if (zoom != null) null else activeSelection?.let { box ->
                            val x = (box.right + box.left) / 2
                            val y = (box.bottom + box.top) / 2
                            val dx = maxOf(.07, (box.right - box.left) * 1.4)
                            val dy = maxOf(.07, (box.bottom - box.top) * 1.4)
                            HudRegion((x - dx).coerceAtLeast(0.0), (y - dy).coerceAtLeast(0.0),
                                (x + dx).coerceAtMost(1.0), (y + dy).coerceAtMost(1.0))
                        }
                    }) { Text(if (zoom == null) "Zoom to refine box" else "Show whole frame") }
                } else if (loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Text(String.format(Locale.ROOT, "%.2f s", scrub.toDouble() * duration / 1_000_000))
                Slider(value = scrub, onValueChange = { scrub = it }, enabled = !state.calibrating,
                    onValueChangeFinished = { frameTime = (scrub.toDouble() * duration).toLong() })
                if (state.replayProfiles.isNotEmpty()) {
                    Text("Save to placement")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (slot in 1..2) {
                            val saved = state.replayProfiles.firstOrNull { it.slot == slot }
                            FilterChip(selected = selectedSlot == slot, enabled = !state.calibrating,
                                onClick = { selectedSlot = slot },
                                label = { Text(if (saved == null) "$slot · Empty" else "$slot · Replace") })
                        }
                    }
                    TextButton(onClick = { reset = true }, enabled = !state.calibrating) { Text("Reset placements") }
                }
                if (state.calibrating) Text("Checking the selected region…")
                (previewError ?: state.calibrationMessage)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selection != null && (!lockPlayer || nameSelection != null) && selectedSlot != null && !loading && bitmap != null && loadedAt == frameTime && !state.calibrating &&
                    frameTime == (scrub.toDouble() * duration).toLong(),
                onClick = { viewModel.confirmCalibration(frameTime, checkNotNull(selection), checkNotNull(selectedSlot), nameSelection.takeIf { lockPlayer }) }
            ) { Text("Validate and save") }
        },
        dismissButton = { TextButton(onClick = viewModel::closeCalibration) { Text("Cancel") } }
    )
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("Reset both HUD placements?") },
        text = { Text("You’ll need to select the counter region again.") },
        confirmButton = {
            TextButton(onClick = {
                reset = false
                selection = null
                nameSelection = null
                selectingName = false
                zoom = null
                selectedSlot = 1
                viewModel.resetCalibration()
            }) { Text("Reset") }
        },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } }
    )
}

@Composable
private fun RegionPreview(bitmap: Bitmap, viewport: HudRegion, region: HudRegion?, enabled: Boolean,
                          onSelect: (HudRegion) -> Unit) {
    var anchor by remember { mutableStateOf<Offset?>(null) }
    var pointer by remember { mutableStateOf<Offset?>(null) }
    val select by rememberUpdatedState(onSelect)
    fun area(start: Offset, end: Offset): HudRegion? {
        val left = minOf(start.x, end.x)
        val top = minOf(start.y, end.y)
        val right = maxOf(start.x, end.x)
        val bottom = maxOf(start.y, end.y)
        if (right - left < .005f || bottom - top < .005f) return null
        return HudRegion(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    }
    val roiWidth = viewport.right - viewport.left
    val roiHeight = viewport.bottom - viewport.top
    Box(Modifier.fillMaxWidth().widthIn(max = 420.dp).aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
        Image(remember(bitmap) { bitmap.asImageBitmap() }, "Match Replay frame", Modifier.matchParentSize())
        Canvas(Modifier.matchParentSize().pointerInput(enabled, viewport) {
            if (!enabled) return@pointerInput
            fun normalized(pos: Offset) = Offset((pos.x / size.width).coerceIn(0f, 1f),
                (pos.y / size.height).coerceIn(0f, 1f))
            detectDragGestures(
                onDragStart = { anchor = normalized(it); pointer = anchor },
                onDrag = { change, _ -> change.consume(); pointer = normalized(change.position) },
                onDragEnd = {
                    val start = anchor
                    val end = pointer
                    if (start != null && end != null) area(start, end)?.let {
                        select(HudRegion(viewport.left + it.left * roiWidth, viewport.top + it.top * roiHeight,
                            viewport.left + it.right * roiWidth, viewport.top + it.bottom * roiHeight))
                    }
                    anchor = null
                    pointer = null
                },
                onDragCancel = { anchor = null; pointer = null }
            )
        }) {
            val start = anchor
            val end = pointer
            val box = if (start != null && end != null) area(start, end) else region?.let {
                val left = ((it.left - viewport.left) / roiWidth).coerceIn(0.0, 1.0)
                val top = ((it.top - viewport.top) / roiHeight).coerceIn(0.0, 1.0)
                val right = ((it.right - viewport.left) / roiWidth).coerceIn(0.0, 1.0)
                val bottom = ((it.bottom - viewport.top) / roiHeight).coerceIn(0.0, 1.0)
                if (left < right && top < bottom) HudRegion(left, top, right, bottom) else null
            }
            box?.let {
                val pos = Offset((it.left * size.width).toFloat(), (it.top * size.height).toFloat())
                val extent = Size(((it.right - it.left) * size.width).toFloat(), ((it.bottom - it.top) * size.height).toFloat())
                drawRect(Color.Black, pos, extent, style = Stroke(3.dp.toPx()))
                drawRect(Color.Yellow, pos, extent, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}
