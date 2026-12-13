package com.vyomyn.ai.feature.prostudio

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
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
import com.vyomyn.ai.domain.model.ClipTransition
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
 * Contextual Pro Studio editing sheets matching 02_auto_and_pro_studios.png (Effects, Colour & Audio, etc.).
 */
@Composable
fun ProStudioActiveToolPanel(
    state: ProStudioUiState,
    ghostAvailability: GhostAvailabilityState,
    voiceOverState: VoiceOverState,
    viewModel: ProStudioViewModel,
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
            // Header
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
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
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
                        onValueChange = { viewModel.trimSelectedClip(it.toLong(), clip.sourceEndUs, continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Trim Out (${FormatUtils.formatPreciseTimeUs(clip.sourceEndUs)})",
                        value = clip.sourceEndUs.toFloat(),
                        range = (clip.sourceStartUs + 200_000L).coerceAtMost(assetDur).toFloat()..assetDur.coerceAtLeast(300_000L).toFloat(),
                        onValueChange = { viewModel.trimSelectedClip(clip.sourceStartUs, it.toLong(), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                }

                ProActivePanel.SPEED -> if (clip != null) {
                    LabeledSliderRow(
                        label = "Playback Speed (${String.format("%.2fx", clip.speed)})",
                        value = clip.speed,
                        range = 0.25f..4.0f,
                        onValueChange = { viewModel.setClipSpeed(it) },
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
                        onValueChange = {
                            viewModel.setClipCrop(NormalizedCrop(it, clip.crop.top, 1f - it, clip.crop.bottom), continuous = true)
                        },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Vertical Crop (${(clip.crop.top * 100).roundToInt()}%)",
                        value = clip.crop.top,
                        range = 0f..0.4f,
                        onValueChange = {
                            viewModel.setClipCrop(NormalizedCrop(clip.crop.left, it, clip.crop.right, 1f - it), continuous = true)
                        },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    Text("Transform (Position / Scale / Rotation)", style = MaterialTheme.typography.labelLarge)
                    LabeledSliderRow(
                        label = "Scale (${String.format("%.2fx", clip.transform.scale)})",
                        value = clip.transform.scale,
                        range = 0.25f..3.0f,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(scale = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Position X (${(clip.transform.positionX * 100).roundToInt()}%)",
                        value = clip.transform.positionX,
                        range = -1f..1f,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(positionX = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Position Y (${(clip.transform.positionY * 100).roundToInt()}%)",
                        value = clip.transform.positionY,
                        range = -1f..1f,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(positionY = it), continuous = true) },
                        onFinished = viewModel::commitContinuousAdjustment
                    )
                    LabeledSliderRow(
                        label = "Rotation (${clip.transform.rotationDegrees.roundToInt()}°)",
                        value = clip.transform.rotationDegrees,
                        range = -180f..180f,
                        onValueChange = { viewModel.setClipTransform(clip.transform.copy(rotationDegrees = it), continuous = true) },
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
                                style = MaterialTheme.typography.bodySmall
                            )
                            IconButton(onClick = { viewModel.deleteKeyframe(kf.id) }, modifier = Modifier.size(32.dp)) {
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

                    Text("Layer Blend Mode", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LayerBlendMode.entries.take(4).forEach { mode ->
                            ObsidianFilterPill(
                                text = mode.label,
                                selected = clip.blendMode == mode,
                                onClick = { viewModel.setClipBlendMode(mode) },
                                modifier = Modifier.weight(1f)
                            )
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
                                            ObsidianFilterPill(
                                                text = tr.label,
                                                selected = clip.transitionIn.type == tr,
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
                                            ObsidianFilterPill(
                                                text = fx.label,
                                                selected = clip.motionEffect.type == fx,
                                                onClick = {
                                                    viewModel.setClipMotionEffect(
                                                        MotionEffectConfig(type = fx, intensity = clip.motionEffect.intensity, durationUs = clip.motionEffect.durationUs)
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
                                    Text("${img.label} (${(img.transform.opacity * 100).roundToInt()}%)", style = MaterialTheme.typography.bodySmall)
                                    IconButton(onClick = { viewModel.deleteImageOverlay(img.id) }) {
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
                    var tab by remember { mutableIntStateOf(0) } // 0 = Colour, 1 = Audio (matches 02_auto_and_pro_studios.png)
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
                        LabeledSliderRow("Brightness (${(g.brightness * 100).roundToInt()})", g.brightness, -1f..1f, { viewModel.updateClipColorGrade(g.copy(brightness = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Exposure (${(g.exposure * 100).roundToInt()})", g.exposure, -1f..1f, { viewModel.updateClipColorGrade(g.copy(exposure = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Contrast (${(g.contrast * 100).roundToInt()})", g.contrast, -1f..1f, { viewModel.updateClipColorGrade(g.copy(contrast = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Saturation (${(g.saturation * 100).roundToInt()})", g.saturation, -1f..1f, { viewModel.updateClipColorGrade(g.copy(saturation = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Temperature (${(g.temperature * 100).roundToInt()})", g.temperature, -1f..1f, { viewModel.updateClipColorGrade(g.copy(temperature = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Tint (${(g.tint * 100).roundToInt()})", g.tint, -1f..1f, { viewModel.updateClipColorGrade(g.copy(tint = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Highlights (${(g.highlights * 100).roundToInt()})", g.highlights, -1f..1f, { viewModel.updateClipColorGrade(g.copy(highlights = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Shadows (${(g.shadows * 100).roundToInt()})", g.shadows, -1f..1f, { viewModel.updateClipColorGrade(g.copy(shadows = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("Sharpness (${(g.sharpness * 100).roundToInt()})", g.sharpness, 0f..1f, { viewModel.updateClipColorGrade(g.copy(sharpness = it), true) }, viewModel::commitContinuousAdjustment)
                        LabeledSliderRow("HSL Saturation (${(g.hslSaturation * 100).roundToInt()})", g.hslSaturation, -1f..1f, { viewModel.updateClipColorGrade(g.copy(hslSaturation = it), true) }, viewModel::commitContinuousAdjustment)

                        Text("3D LUTs", style = MaterialTheme.typography.labelLarge)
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

                        // Voice-Over with on-demand RECORD_AUDIO permission request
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

                        // Video Clip Audio Mix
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
                            onValueChange = { viewModel.updateSelectedVideoAudio(volume = it, continuous = true) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )
                        LabeledSliderRow(
                            label = "Fade In (${String.format("%.1fs", clip.fadeInUs / 1_000_000f)})",
                            value = clip.fadeInUs / 1_000_000f,
                            range = 0f..5f,
                            onValueChange = { viewModel.updateSelectedVideoAudio(fadeInUs = (it * 1_000_000L).toLong(), continuous = true) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )
                        LabeledSliderRow(
                            label = "Fade Out (${String.format("%.1fs", clip.fadeOutUs / 1_000_000f)})",
                            value = clip.fadeOutUs / 1_000_000f,
                            range = 0f..5f,
                            onValueChange = { viewModel.updateSelectedVideoAudio(fadeOutUs = (it * 1_000_000L).toLong(), continuous = true) },
                            onFinished = viewModel::commitContinuousAdjustment
                        )

                        state.selectedAudioClip?.let { aClip ->
                            Text("Selected Audio Track: ${aClip.label}", style = MaterialTheme.typography.titleSmall)
                            LabeledSliderRow(
                                label = "Track Volume (${(aClip.volume * 100).roundToInt()}%)",
                                value = aClip.volume,
                                range = 0f..2f,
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
                    }
                }

                ProActivePanel.TEXT_EDITOR -> {
                    var draftText by remember { mutableStateOf("") }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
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
                            viewModel.addTextOverlay(draftText.ifBlank { "VYOMYN AI" }, isWatermark = true)
                            draftText = ""
                        }, modifier = Modifier.weight(1f))
                    }

                    val activeText = doc.textOverlays.find { it.id == state.selectedTextOverlayId }
                        ?: doc.textOverlays.lastOrNull()
                    if (activeText != null) {
                        Text("Active Layer: \"${activeText.text}\"", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextAnimationType.entries.take(4).forEach { anim ->
                                ObsidianFilterPill(
                                    text = anim.label,
                                    selected = activeText.animation == anim,
                                    onClick = { viewModel.updateTextOverlay(activeText.id, animation = anim) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        LabeledSliderRow(
                            label = "Opacity (${(activeText.transform.opacity * 100).roundToInt()}%)",
                            value = activeText.transform.opacity,
                            range = 0.1f..1f,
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

@Composable
private fun LabeledSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = ObsidianColors.TextSecondary
        )
        ObsidianSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onFinished,
            valueRange = range
        )
    }
}
