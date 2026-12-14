package com.vyomyn.ai.feature.prostudio

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianFilterPill
import com.vyomyn.ai.core.designsystem.ObsidianPrimaryButton
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.core.designsystem.ObsidianSlider
import com.vyomyn.ai.core.designsystem.ObsidianSwitch
import com.vyomyn.ai.core.designsystem.obsidianPressable
import com.vyomyn.ai.domain.model.LayerBlendMode
import com.vyomyn.ai.domain.model.MaskShape
import com.vyomyn.ai.domain.model.MotionEffectConfig
import com.vyomyn.ai.domain.model.MotionEffectType
import com.vyomyn.ai.domain.model.NormalizedCrop
import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.TextAnimationType
import com.vyomyn.ai.domain.model.TransitionType
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.ghost.api.GhostCapability
import com.vyomyn.ai.media.audio.VoiceOverState
import com.vyomyn.ai.media.effects.VyomynLutFactory
import kotlin.math.roundToInt

/**
 * Contextual Pro Studio editing sheets matching 02_auto_and_pro_studios.png:
 * - Visual preview swatches for Transitions & Motion Effects (including Glitch) (V2, E21)
 * - Direct Audio sub-tab entry when tapped from Audio category (V2)
 * - All 4 built-in 3D LUTs + LUT intensity + custom .cube (E23)
 * - Full 3-channel HSL (Hue / Saturation / Luminance) + Sharpness (E22)
 * - All 5 blend modes (including Add) + Mask feather & invert (E26, E27)
 * - Pre-gesture undo checkpointing on all continuous sliders (E12)
 * - Beat marker deletion controls (E19)
 */
@Composable
fun ProStudioActiveToolPanel(
    state: ProStudioUiState,
    ghostAvailability: GhostAvailabilityState,
    voiceOverState: VoiceOverState,
    viewModel: ProStudioViewModel,
    initialColourAudioTab: Int = 0,
    onOpenGhostManagement: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clip = state.selectedVideoClip
    val doc = state.document ?: return

    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { viewModel.importCustomCubeLut(it) }
    }
    val musicPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { viewModel.importLocalMusic(it) }
    }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val textId = state.selectedTextOverlayId ?: doc.textOverlays.lastOrNull()?.id
        if (uri != null && textId != null) viewModel.importCustomFont(textId, uri)
    }
    val imageOverlayPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        uri?.let { viewModel.importImageOverlay(it, isPiP = true) }
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startVoiceOverRecording()
    }

    ObsidianCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("pro_active_panel_${state.activePanel.name.lowercase()}"),
        cornerRadius = 18.dp,
        accentGlow = true,
        contentPadding = PaddingValues(14.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val title = when (state.activePanel) {
                    ProActivePanel.TRIM -> "Trim Clip"
                    ProActivePanel.SPEED -> "Speed & Speed Ramping"
                    ProActivePanel.CROP_TRANSFORM -> "Crop & Transform"
                    ProActivePanel.KEYFRAMES_MASK -> "Keyframes, Masks & Blend"
                    ProActivePanel.EFFECTS -> "Effects & Transitions"
                    ProActivePanel.COLOUR_AUDIO -> "Colour & Audio"
                    ProActivePanel.TEXT_EDITOR -> "Text, Captions & Overlays"
                    ProActivePanel.GHOST_ASSIST -> "GHOST Assist"
                    ProActivePanel.NONE -> ""
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close tool panel", tint = ObsidianColors.IconPrimary)
                }
            }

            when (state.activePanel) {
                ProActivePanel.TRIM -> if (clip != null) {
                    val assetDur = doc.assets.find { it.id == clip.assetId }?.durationUs?.coerceAtLeast(clip.sourceEndUs)
                        ?: clip.sourceEndUs
                    LabeledSliderRow(
                        label = "Trim In (${FormatUtils.formatPreciseTimeUs(clip.sourceStartUs)})",
                        value = clip.sourceStartUs.toFloat(),
                        range = 0f..(assetDur - 200_000L).coerceAtLeast(100_000L).toFloat(),
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.trimSelectedClip(it.toLong(), clip.sourceEndUs, continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Trim Out (${FormatUtils.formatPreciseTimeUs(clip.sourceEndUs)})",
                        value = clip.sourceEndUs.toFloat(),
                        range = (clip.sourceStartUs + 200_000L).coerceAtMost(assetDur).toFloat()..assetDur.coerceAtLeast(300_000L).toFloat(),
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.trimSelectedClip(clip.sourceStartUs, it.toLong(), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                }

                ProActivePanel.SPEED -> if (clip != null) {
                    LabeledSliderRow(
                        label = "Playback Speed (${String.format("%.2fx", clip.speed)})",
                        value = clip.speed,
                        range = 0.25f..4.0f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.setClipSpeed(it, continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    Text("Speed Ramp Presets", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ObsidianFilterPill(
                            text = "Flat",
                            selected = clip.speedRampPoints.isEmpty(),
                            onClick = { viewModel.setClipSpeedRamp(emptyList()) },
                            modifier = Modifier.weight(1f)
                        )
                        ObsidianFilterPill(
                            text = "Montage Dip",
                            selected = clip.speedRampPoints.size == 3 && clip.speedRampPoints[1].speed < 0.8f,
                            onClick = {
                                viewModel.setClipSpeedRamp(
                                    listOf(
                                        SpeedRampPoint(0f, 1.8f),
                                        SpeedRampPoint(0.5f, 0.45f),
                                        SpeedRampPoint(1f, 1.8f)
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                        ObsidianFilterPill(
                            text = "Clutch Boost",
                            selected = clip.speedRampPoints.size == 3 && clip.speedRampPoints[1].speed > 1.5f,
                            onClick = {
                                viewModel.setClipSpeedRamp(
                                    listOf(
                                        SpeedRampPoint(0f, 0.7f),
                                        SpeedRampPoint(0.5f, 2.2f),
                                        SpeedRampPoint(1f, 0.8f)
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                ProActivePanel.CROP_TRANSFORM -> if (clip != null) {
                    Text("Crop Insets", style = MaterialTheme.typography.labelLarge)
                    LabeledSliderRow(
                        label = "Horizontal Crop (${(clip.crop.left * 100).roundToInt()}%)",
                        value = clip.crop.left,
                        range = 0f..0.4f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = {
                            viewModel.setClipCrop(NormalizedCrop(it, clip.crop.top, 1f - it, clip.crop.bottom), continuous = true)
                        },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Vertical Crop (${(clip.crop.top * 100).roundToInt()}%)",
                        value = clip.crop.top,
                        range = 0f..0.4f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = {
                            viewModel.setClipCrop(NormalizedCrop(clip.crop.left, it, clip.crop.right, 1f - it), continuous = true)
                        },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    Text("Transform (Position / Scale / Rotation / Opacity)", style = MaterialTheme.typography.labelLarge)
                    LabeledSliderRow(
                        label = "Scale (${String.format("%.2fx", clip.transform.scale)})",
                        value = clip.transform.scale,
                        range = 0.25f..3.0f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(scale = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Position X (${(clip.transform.positionX * 100).roundToInt()}%)",
                        value = clip.transform.positionX,
                        range = -1f..1f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(positionX = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Position Y (${(clip.transform.positionY * 100).roundToInt()}%)",
                        value = clip.transform.positionY,
                        range = -1f..1f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(positionY = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Rotation (${clip.transform.rotationDegrees.roundToInt()}°)",
                        value = clip.transform.rotationDegrees,
                        range = -180f..180f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(rotationDegrees = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Opacity (${(clip.transform.opacity * 100).roundToInt()}%)",
                        value = clip.transform.opacity,
                        range = 0.05f..1f,
                        onDragStart = viewModel::recordUndoCheckpoint,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(opacity = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ObsidianSecondaryButton("Rotate 90°", onClick = viewModel::rotateSelectedClip, modifier = Modifier.weight(1f))
                        ObsidianSecondaryButton("Flip H", onClick = { viewModel.flipSelectedClip(true) }, modifier = Modifier.weight(1f))
                        ObsidianSecondaryButton("Flip V", onClick = { viewModel.flipSelectedClip(false) }, modifier = Modifier.weight(1f))
                    }
                }

                ProActivePanel.KEYFRAMES_MASK -> if (clip != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Transform Keyframes (${clip.keyframes.size})", style = MaterialTheme.typography.titleSmall)
                        ObsidianSecondaryButton(
                            text = "+ Add Keyframe",
                            onClick = viewModel::addKeyframeAtPlayhead
                        )
                    }
                    clip.keyframes.forEach { kf ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${FormatUtils.formatPreciseTimeUs(kf.timeOffsetUs)} • Scale ${String.format("%.1fx", kf.transform.scale)} • Rot ${kf.transform.rotationDegrees.roundToInt()}°",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.deleteKeyframe(kf.id) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete keyframe", tint = ObsidianColors.StatusError)
                            }
                        }
                    }

                    Text("Mask Shape", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MaskShape.entries.forEach { shape ->
                            ObsidianFilterPill(
                                text = shape.label,
                                selected = clip.mask.shape == shape,
                                onClick = { viewModel.setClipMask(clip.mask.copy(shape = shape)) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    if (clip.mask.shape != MaskShape.NONE) {
                        LabeledSliderRow(
                            label = "Mask Feather (${(clip.mask.feather * 100).roundToInt()}%)",
                            value = clip.mask.feather,
                            range = 0f..0.5f,
                            onDragStart = viewModel::recordUndoCheckpoint,
                            onValueChange = { viewModel.setClipMask(clip.mask.copy(feather = it)) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Invert Mask", style = MaterialTheme.typography.bodyMedium)
                            ObsidianSwitch(
                                checked = clip.mask.inverted,
                                onCheckedChange = { viewModel.setClipMask(clip.mask.copy(inverted = it)) }
                            )
                        }
                    }

                    Text("Layer Blend Mode", style = MaterialTheme.typography.labelLarge)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LayerBlendMode.entries.chunked(3).forEach { rowModes ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                rowModes.forEach { mode ->
                                    ObsidianFilterPill(
                                        text = mode.label,
                                        selected = clip.blendMode == mode,
                                        onClick = { viewModel.setClipBlendMode(mode) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                ProActivePanel.EFFECTS -> if (clip != null) {
                    var fxTab by remember { mutableIntStateOf(0) } // 0=Transition, 1=Motion FX, 2=Overlay
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Transition", "Motion FX", "Overlay").forEachIndexed { idx, lbl ->
                            ObsidianFilterPill(
                                text = lbl,
                                selected = fxTab == idx,
                                onClick = { fxTab = idx },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    when (fxTab) {
                        0 -> {
                            Text("Transition In", style = MaterialTheme.typography.labelLarge)
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                TransitionType.entries.chunked(3).forEach { rowItems ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        rowItems.forEach { tr ->
                                            VisualEffectSwatchTile(
                                                label = tr.label,
                                                selected = clip.transitionIn.type == tr,
                                                swatchIndex = tr.ordinal,
                                                onClick = {
                                                    viewModel.setClipTransition(
                                                        incoming = true,
                                                        transition = clip.transitionIn.copy(type = tr)
                                                    )
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                            Text("Duration", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(500_000L to "0.5s", 1_000_000L to "1.0s", 1_500_000L to "1.5s").forEach { (us, lbl) ->
                                    ObsidianFilterPill(
                                        text = lbl,
                                        selected = clip.transitionIn.durationUs == us,
                                        onClick = {
                                            viewModel.setClipTransition(true, clip.transitionIn.copy(durationUs = us))
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                        1 -> {
                            Text("Motion & Filter FX", style = MaterialTheme.typography.labelLarge)
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                MotionEffectType.entries.chunked(3).forEach { rowItems ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        rowItems.forEach { fx ->
                                            VisualEffectSwatchTile(
                                                label = fx.label,
                                                selected = clip.motionEffect.type == fx,
                                                swatchIndex = fx.ordinal + 4,
                                                onClick = {
                                                    viewModel.setClipMotionEffect(
                                                        MotionEffectConfig(
                                                            type = fx,
                                                            intensity = clip.motionEffect.intensity,
                                                            durationUs = clip.motionEffect.durationUs
                                                        )
                                                    )
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                            LabeledSliderRow(
                                label = "Intensity (${(clip.motionEffect.intensity * 100).roundToInt()}%)",
                                value = clip.motionEffect.intensity,
                                range = 0f..1f,
                                onDragStart = viewModel::recordUndoCheckpoint,
                                onValueChange = { viewModel.setClipMotionEffect(clip.motionEffect.copy(intensity = it)) },
                                onFinished = viewModel::commitContinuousAdjustment
                            )
                        }
                        2 -> {
                            Text("Image & Picture-in-Picture Overlays", style = MaterialTheme.typography.labelLarge)
                            ObsidianSecondaryButton(
                                text = "Import Image / PiP Overlay",
                                onClick = {
                                    imageOverlayPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            doc.imageOverlays.forEach { img ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${img.label} (${(img.transform.opacity * 100).roundToInt()}%)",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = { viewModel.deleteImageOverlay(img.id) }, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove image overlay", tint = ObsidianColors.StatusError)
                                    }
                                }
                            }
                        }
                    }

                    ObsidianPrimaryButton(
                        text = "Apply",
                        onClick = onDismiss,
                        modifier = Modifier.fillMaxWidth(),
                        trailingContent = { Icon(Icons.Outlined.Check, contentDescription = null, tint = ObsidianColors.TextPrimary) }
                    )
                }

                ProActivePanel.COLOUR_AUDIO -> if (clip != null) {
                    var tab by remember { mutableIntStateOf(initialColourAudioTab) }
                    LaunchedEffect(initialColourAudioTab) {
                        tab = initialColourAudioTab
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ObsidianFilterPill("Colour", selected = tab == 0, onClick = { tab = 0 }, modifier = Modifier.weight(1f))
                        ObsidianFilterPill("Audio", selected = tab == 1, onClick = { tab = 1 }, modifier = Modifier.weight(1f))
                    }

                    if (tab == 0) {
                        val g = clip.colorGrade
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Before / After Preview", style = MaterialTheme.typography.bodySmall)
                            ObsidianSwitch(
                                checked = state.showBeforeAfterOriginal,
                                onCheckedChange = viewModel::setBeforeAfterOriginal
                            )
                        }
                        LabeledSliderRow("Brightness (${(g.brightness * 100).roundToInt()})", g.brightness, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(brightness = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Exposure (${(g.exposure * 100).roundToInt()})", g.exposure, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(exposure = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Contrast (${(g.contrast * 100).roundToInt()})", g.contrast, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(contrast = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Saturation (${(g.saturation * 100).roundToInt()})", g.saturation, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(saturation = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Temperature (${(g.temperature * 100).roundToInt()})", g.temperature, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(temperature = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Tint (${(g.tint * 100).roundToInt()})", g.tint, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(tint = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Highlights (${(g.highlights * 100).roundToInt()})", g.highlights, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(highlights = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Shadows (${(g.shadows * 100).roundToInt()})", g.shadows, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(shadows = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Sharpness (${(g.sharpness * 100).roundToInt()})", g.sharpness, 0f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(sharpness = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("HSL Hue Shift (${g.hslHueShift.roundToInt()}°)", g.hslHueShift, -180f..180f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(hslHueShift = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("HSL Saturation (${(g.hslSaturation * 100).roundToInt()})", g.hslSaturation, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(hslSaturation = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("HSL Lightness (${(g.hslLightness * 100).roundToInt()})", g.hslLightness, -1f..1f, viewModel::recordUndoCheckpoint, { viewModel.updateClipColorGrade(g.copy(hslLightness = it), true) }, viewModel::commitContinuousAdjustment)

                        Text("3D LUTs", style = MaterialTheme.typography.labelLarge)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ObsidianFilterPill("None", g.lutPresetId == null && g.customLutPath == null, {
                                    viewModel.updateClipColorGrade(g.copy(lutPresetId = null, customLutPath = null))
                                }, modifier = Modifier.weight(1f))
                                VyomynLutFactory.builtInPresets.take(2).forEach { lut ->
                                    ObsidianFilterPill(lut.name.substringBefore(' '), g.lutPresetId == lut.id, {
                                        viewModel.updateClipColorGrade(g.copy(lutPresetId = lut.id, customLutPath = null))
                                    }, modifier = Modifier.weight(1f))
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                VyomynLutFactory.builtInPresets.drop(2).forEach { lut ->
                                    ObsidianFilterPill(lut.name.substringBefore(' '), g.lutPresetId == lut.id, {
                                        viewModel.updateClipColorGrade(g.copy(lutPresetId = lut.id, customLutPath = null))
                                    }, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                        if (g.lutPresetId != null || g.customLutPath != null) {
                            LabeledSliderRow(
                                label = "LUT Intensity (${(g.lutIntensity * 100).roundToInt()}%)",
                                value = g.lutIntensity,
                                range = 0f..1f,
                                onDragStart = viewModel::recordUndoCheckpoint,
                                onValueChange = { viewModel.updateClipColorGrade(g.copy(lutIntensity = it), true) },
                                onFinished = viewModel::commitContinuousAdjustment
                            )
                        }
                        ObsidianSecondaryButton(
                            text = if (g.customLutPath != null) "Custom .cube LUT Active (Change)" else "Import .cube 3D LUT File",
                            onClick = { lutPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ObsidianSecondaryButton("Reset", onClick = viewModel::resetClipColorGrade, modifier = Modifier.weight(1f))
                            ObsidianPrimaryButton("Apply", onClick = onDismiss, modifier = Modifier.weight(1f))
                        }
                    } else {
                        // Audio Tools Tab
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ObsidianSecondaryButton(
                                text = "Import Music",
                                onClick = { musicPicker.launch(arrayOf("audio/*")) },
                                modifier = Modifier.weight(1f),
                                leadingContent = { Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(16.dp)) }
                            )
                            ObsidianSecondaryButton(
                                text = "Extract Audio",
                                onClick = viewModel::extractAudioFromSelectedVideo,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        ObsidianSecondaryButton(
                            text = if (voiceOverState.isRecording) {
                                "Stop Voice-Over (${voiceOverState.elapsedMs / 1000}s)"
                            } else {
                                "Record Voice-Over"
                            },
                            destructive = voiceOverState.isRecording,
                            onClick = {
                                if (voiceOverState.isRecording) {
                                    viewModel.stopVoiceOverRecording()
                                } else {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) viewModel.startVoiceOverRecording()
                                    else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            leadingContent = {
                                Icon(
                                    imageVector = if (voiceOverState.isRecording) Icons.Outlined.Stop else Icons.Outlined.Mic,
                                    contentDescription = null,
                                    tint = if (voiceOverState.isRecording) ObsidianColors.StatusError else ObsidianColors.IconPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Mute Video Audio", style = MaterialTheme.typography.bodyMedium)
                            ObsidianSwitch(
                                checked = clip.muted,
                                onCheckedChange = { viewModel.updateSelectedVideoAudio(muted = it) }
                            )
                        }
                        LabeledSliderRow(
                            label = "Clip Volume (${(clip.volume * 100).roundToInt()}%)",
                            value = clip.volume,
                            range = 0f..2f,
                            onDragStart = viewModel::recordUndoCheckpoint,
                            onValueChange = { viewModel.updateSelectedVideoAudio(volume = it, continuous = true) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )
                        LabeledSliderRow(
                            label = "Fade In (${String.format("%.1fs", clip.fadeInUs / 1_000_000f)})",
                            value = clip.fadeInUs / 1_000_000f,
                            range = 0f..5f,
                            onDragStart = viewModel::recordUndoCheckpoint,
                            onValueChange = { viewModel.updateSelectedVideoAudio(fadeInUs = (it * 1_000_000L).toLong(), continuous = true) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )
                        LabeledSliderRow(
                            label = "Fade Out (${String.format("%.1fs", clip.fadeOutUs / 1_000_000f)})",
                            value = clip.fadeOutUs / 1_000_000f,
                            range = 0f..5f,
                            onDragStart = viewModel::recordUndoCheckpoint,
                            onValueChange = { viewModel.updateSelectedVideoAudio(fadeOutUs = (it * 1_000_000L).toLong(), continuous = true) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )

                        state.selectedAudioClip?.let { aClip ->
                            Text("Selected Audio Track: ${aClip.label}", style = MaterialTheme.typography.titleSmall)
                            LabeledSliderRow(
                                label = "Track Volume (${(aClip.volume * 100).roundToInt()}%)",
                                value = aClip.volume,
                                range = 0f..2f,
                                onDragStart = viewModel::recordUndoCheckpoint,
                                onValueChange = { viewModel.updateSelectedAudioTrack(volume = it, continuous = true) },
                                onFinished = viewModel::commitContinuousAdjustment
                            )
                            ObsidianSecondaryButton(
                                text = "Remove Selected Audio Track",
                                destructive = true,
                                onClick = viewModel::deleteSelectedAudioTrack,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        ObsidianSecondaryButton(
                            text = "+ Add Manual Beat Marker at Playhead (${doc.beatMarkers.size})",
                            onClick = viewModel::addManualBeatMarkerAtPlayhead,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (doc.beatMarkers.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                doc.beatMarkers.forEach { bm ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "Beat @ ${FormatUtils.formatPreciseTimeUs(bm.timeUs)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ObsidianColors.TextSecondary
                                        )
                                        IconButton(
                                            onClick = { viewModel.removeBeatMarker(bm.id) },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete beat marker", tint = ObsidianColors.StatusError)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                ProActivePanel.TEXT_EDITOR -> {
                    var draftText by remember { mutableStateOf("") }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ObsidianColors.SurfaceInput)
                            .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        if (draftText.isEmpty()) {
                            Text("Enter title, manual caption, or watermark...", style = MaterialTheme.typography.bodyMedium, color = ObsidianColors.TextMuted)
                        }
                        BasicTextField(
                            value = draftText,
                            onValueChange = { draftText = it.take(80) },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = ObsidianColors.TextPrimary),
                            cursorBrush = SolidColor(ObsidianColors.OrangeCore),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ObsidianSecondaryButton("Add Title", onClick = {
                            viewModel.addTextOverlay(draftText, isCaption = false)
                            draftText = ""
                        }, modifier = Modifier.weight(1f))
                        ObsidianSecondaryButton("Caption", onClick = {
                            viewModel.addTextOverlay(draftText, isCaption = true)
                            draftText = ""
                        }, modifier = Modifier.weight(1f))
                        ObsidianSecondaryButton("Watermark", onClick = {
                            viewModel.addTextOverlay(draftText.ifBlank { "VYOMYN Studio" }, isWatermark = true)
                            draftText = ""
                        }, modifier = Modifier.weight(1f))
                    }

                    val activeText = doc.textOverlays.find { it.id == state.selectedTextOverlayId }
                        ?: doc.textOverlays.lastOrNull()
                    if (activeText != null) {
                        Text("Active Layer: \"${activeText.text}\"", style = MaterialTheme.typography.titleSmall)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextAnimationType.entries.chunked(3).forEach { rowAnims ->
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    rowAnims.forEach { anim ->
                                        ObsidianFilterPill(
                                            text = anim.label,
                                            selected = activeText.animation == anim,
                                            onClick = { viewModel.updateTextOverlay(activeText.id, animation = anim) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                        LabeledSliderRow(
                            label = "Opacity (${(activeText.transform.opacity * 100).roundToInt()}%)",
                            value = activeText.transform.opacity,
                            range = 0.1f..1f,
                            onDragStart = viewModel::recordUndoCheckpoint,
                            onValueChange = { viewModel.updateTextOverlay(activeText.id, opacity = it) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ObsidianSecondaryButton(
                                text = "Import Custom Font (.ttf)",
                                onClick = { fontPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f)
                            )
                            ObsidianSecondaryButton(
                                text = "Delete Text",
                                destructive = true,
                                onClick = { viewModel.deleteTextOverlay(activeText.id) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                ProActivePanel.GHOST_ASSIST -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = ObsidianColors.OrangeCore)
                        Text(
                            text = if (ghostAvailability is GhostAvailabilityState.Available) {
                                "GHOST Runtime Active"
                            } else {
                                "GHOST Runtime Required (Not Installed)"
                            },
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                    Text(
                        text = "All GHOST Assist tools are capability-gated. No substitute cloud AI or fake heuristics are used.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    GhostCapability.entries.forEach { cap ->
                        ObsidianSecondaryButton(
                            text = "${cap.displayName} — Unavailable",
                            onClick = { viewModel.requestGhostCapability(cap) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    ObsidianPrimaryButton(
                        text = "Open GHOST Engine Management",
                        onClick = onOpenGhostManagement,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                ProActivePanel.NONE -> Unit
            }
        }
    }
}

/**
 * Visual preview tile for Transitions & Motion Effects matching 02_auto_and_pro_studios.png Panel 4.
 */
@Composable
private fun VisualEffectSwatchTile(
    label: String,
    selected: Boolean,
    swatchIndex: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 68.dp)
            .clip(shape)
            .background(if (selected) Color(0xFF231D18) else ObsidianColors.SurfaceCardMid)
            .border(
                width = if (selected) 1.4.dp else 1.dp,
                color = if (selected) ObsidianColors.OrangeBorder else ObsidianColors.BevelMid,
                shape = shape
            )
            .obsidianPressable(onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF101216))
        ) {
            val w = size.width
            val h = size.height
            when (swatchIndex % 6) {
                0 -> drawRect(
                    brush = Brush.horizontalGradient(listOf(Color(0xFF2B2F3A), Color(0xFF121419)))
                )
                1 -> drawRect(
                    brush = Brush.horizontalGradient(listOf(Color(0xFF2D3340), ObsidianColors.OrangeCore.copy(alpha = 0.55f), Color(0xFF14161C)))
                )
                2 -> {
                    drawRect(color = Color(0xFF1E222B), size = Size(w * 0.52f, h))
                    drawRect(color = Color(0xFF343A48), topLeft = Offset(w * 0.52f, 0f), size = Size(w * 0.48f, h))
                }
                3 -> drawCircle(
                    brush = Brush.radialGradient(listOf(ObsidianColors.OrangeBright.copy(alpha = 0.7f), Color(0xFF12141A))),
                    radius = w * 0.45f,
                    center = Offset(w * 0.5f, h * 0.5f)
                )
                4 -> {
                    drawRect(color = Color(0xFF161820))
                    drawRect(color = Color(0x66FF4D4D), topLeft = Offset(w * 0.18f, h * 0.25f), size = Size(w * 0.55f, h * 0.22f))
                    drawRect(color = Color(0x664DA6FF), topLeft = Offset(w * 0.28f, h * 0.52f), size = Size(w * 0.52f, h * 0.22f))
                }
                else -> {
                    drawRect(
                        brush = Brush.linearGradient(listOf(Color(0xFF282D38), Color(0xFF0C0D10)))
                    )
                    drawLine(ObsidianColors.OrangeBright, Offset(w * 0.15f, h * 0.8f), Offset(w * 0.85f, h * 0.2f), 2.dp.toPx())
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = if (selected) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LabeledSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onDragStart: () -> Unit,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit
) {
    var dragging by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = ObsidianColors.TextSecondary
        )
        ObsidianSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = { next ->
                if (!dragging) {
                    dragging = true
                    onDragStart()
                }
                onValueChange(next)
            },
            onValueChangeFinished = {
                dragging = false
                onFinished()
            },
            valueRange = range
        )
    }
}
