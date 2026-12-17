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

