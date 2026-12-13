package com.vyomyn.ai.feature.prostudio

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Animation
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianFilterPill
import com.vyomyn.ai.core.designsystem.ObsidianPrimaryButton
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.core.designsystem.ObsidianSlider
import com.vyomyn.ai.core.designsystem.ObsidianTopBar
import com.vyomyn.ai.core.designsystem.obsidianPressable
import com.vyomyn.ai.data.repository.SaveState
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.BitratePreset
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.media.export.ExportOutputValidator
import kotlinx.coroutines.launch
import java.io.File

/**
 * Responsive Portrait & Landscape Pro Studio Workspace matching 02_auto_and_pro_studios.png.
 */
@Composable
fun ProStudioWorkspaceScreen(
    projectId: String,
    viewModel: ProStudioViewModel,
    onBack: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenGhostManagement: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val saveState by viewModel.saveState.collectAsStateWithLifecycle()
    val ghostAvailability by viewModel.ghostAvailability.collectAsStateWithLifecycle()
    val voiceOverState by viewModel.voiceOverState.collectAsStateWithLifecycle()

    LaunchedEffect(projectId) {
        viewModel.openProject(projectId)
    }

    DisposableEffect(projectId) {
        onDispose { viewModel.flushOnExit() }
    }

    BackHandler {
        when {
            state.isFullscreenPreview -> viewModel.toggleFullscreen()
            state.activePanel != ProActivePanel.NONE -> viewModel.openPanel(ProActivePanel.NONE)
            else -> {
                viewModel.flushOnExit()
                onBack()
            }
        }
    }

    val addVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 8)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importAdditionalVideos(uris)
    }

    var relinkingAssetId by remember { mutableStateOf<String?>(null) }
    val relinkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val id = relinkingAssetId
        if (uri != null && id != null) viewModel.relinkMissingAsset(id, uri)
        relinkingAssetId = null
    }

    val doc = state.document

    ObsidianScreenBackground {
        if (state.isLoading || doc == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(color = ObsidianColors.OrangeCore)
                    Text(state.statusNotice ?: "Loading project timeline...", style = MaterialTheme.typography.bodyMedium)
                }
            }
            return@ObsidianScreenBackground
        }

        if (state.isFullscreenPreview) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                ProStudioVideoPreviewSurface(
                    state = state,
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize()
                )
                IconButton(
                    onClick = viewModel::toggleFullscreen,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                ) {
                    Icon(Icons.Outlined.FullscreenExit, contentDescription = "Exit fullscreen", tint = Color.White)
                }
            }
            return@ObsidianScreenBackground
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            val isLandscape = maxWidth > maxHeight && maxWidth >= 600.dp

            Column(modifier = Modifier.fillMaxSize()) {
                // Top Workspace Bar matching 02_auto_and_pro_studios.png: Back, Title + Autosave indicator, Undo, Redo, Export
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        viewModel.flushOnExit()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = ObsidianColors.IconPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = doc.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val saveText = when (saveState) {
                            is SaveState.Saving -> "Saving..."
                            is SaveState.Saved -> "Saved • Rev ${(saveState as SaveState.Saved).revision}"
                            is SaveState.Failed -> "Save failed: ${(saveState as SaveState.Failed).message}"
                            SaveState.Idle -> "Rev ${doc.revision} • ${doc.aspectRatio.label}"
                        }
                        Text(
                            text = saveText,
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                            color = if (saveState is SaveState.Failed) ObsidianColors.StatusError else ObsidianColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = viewModel::undo,
                        enabled = state.canUndo,
                        modifier = Modifier.testTag("pro_undo_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.Undo,
                            contentDescription = "Undo",
                            tint = if (state.canUndo) ObsidianColors.IconPrimary else ObsidianColors.TextMuted
                        )
                    }
                    IconButton(
                        onClick = viewModel::redo,
                        enabled = state.canRedo,
                        modifier = Modifier.testTag("pro_redo_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.Redo,
                            contentDescription = "Redo",
                            tint = if (state.canRedo) ObsidianColors.IconPrimary else ObsidianColors.TextMuted
                        )
                    }
                    Box(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF28190E))
                            .border(1.2.dp, ObsidianColors.OrangeBorder, RoundedCornerShape(10.dp))
                            .testTag("pro_export_button")
                            .obsidianPressable(onClick = onOpenExport)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            Icons.Outlined.IosShare,
                            contentDescription = "Export project",
                            tint = ObsidianColors.OrangeBright,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Missing media warning & relink bar
                if (doc.hasMissingAssets) {
                    val missing = doc.assets.first { it.isMissing }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x33F5A623))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = ObsidianColors.StatusWarning, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Missing media: ${missing.displayName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianColors.StatusWarning,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ObsidianSecondaryButton(
                            text = "Relink",
                            onClick = {
                                relinkingAssetId = missing.id
                                relinkPicker.launch(arrayOf("*/*"))
                            }
                        )
                    }
                }

                // Status notice banner
                state.statusNotice?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.OrangeBright, modifier = Modifier.weight(1f))
                        Text(
                            "Dismiss",
                            style = MaterialTheme.typography.labelSmall,
                            color = ObsidianColors.TextMuted,
                            modifier = Modifier.obsidianPressable(onClick = viewModel::clearNotice).padding(4.dp)
                        )
                    }
                }

                if (isLandscape) {
                    // Responsive Landscape Split Workspace
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(0.46f)) {
                            ProStudioVideoPreviewSurface(
                                state = state,
                                viewModel = viewModel,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                            )
                            PreviewTransportBar(state = state, viewModel = viewModel)
                        }
                        Column(
                            modifier = Modifier
                                .weight(0.54f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ProCategoryTabsRow(
                                activeCategory = state.activeCategory,
                                onSelectCategory = { cat ->
                                    viewModel.selectCategory(cat)
                                    when (cat) {
                                        ProToolCategory.EFFECTS -> viewModel.openPanel(ProActivePanel.EFFECTS)
                                        ProToolCategory.AUDIO -> viewModel.openPanel(ProActivePanel.COLOUR_AUDIO)
                                        ProToolCategory.TEXT -> viewModel.openPanel(ProActivePanel.TEXT_EDITOR)
                                        ProToolCategory.GHOST -> viewModel.openPanel(ProActivePanel.GHOST_ASSIST)
                                        ProToolCategory.EDIT -> viewModel.openPanel(ProActivePanel.NONE)
                                    }
                                }
                            )
                            if (state.activePanel != ProActivePanel.NONE) {
                                ProStudioActiveToolPanel(
                                    state = state,
                                    ghostAvailability = ghostAvailability,
                                    voiceOverState = voiceOverState,
                                    viewModel = viewModel,
                                    onOpenGhostManagement = onOpenGhostManagement,
                                    onDismiss = { viewModel.openPanel(ProActivePanel.NONE) },
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                ProStudioMultiTrackTimeline(
                                    doc = doc,
                                    playheadUs = state.playheadUs,
                                    selectedVideoClipId = state.selectedVideoClip?.id,
                                    selectedAudioClipId = state.selectedAudioClip?.id,
                                    selectedTextOverlayId = state.selectedTextOverlayId,
                                    zoomPxPerSec = state.timelineZoomPxPerSec,
                                    snapEnabled = state.snapEnabled,
                                    thumbnails = state.thumbnailsByAssetId,
                                    waveforms = state.waveformsByAssetId,
                                    onSeek = viewModel::seekToUs,
                                    onDragEnded = viewModel::onTimelineDragEnded,
                                    onSelectVideoClip = viewModel::selectVideoClip,
                                    onSelectAudioClip = viewModel::selectAudioClip,
                                    onSelectTextOverlay = viewModel::selectTextOverlay,
                                    onAddVideoClick = {
                                        addVideoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                                    },
                                    onZoomIn = { viewModel.adjustZoom(1.25f) },
                                    onZoomOut = { viewModel.adjustZoom(0.8f) },
                                    onToggleSnap = viewModel::toggleSnap,
                                    modifier = Modifier.weight(1f)
                                )
                                ProContextualActionDock(viewModel = viewModel, state = state)
                            }
                        }
                    }
                } else {
                    // Portrait Workspace matching 02_auto_and_pro_studios.png Panel 3 exactly
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProStudioVideoPreviewSurface(
                            state = state,
                            viewModel = viewModel,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(if (state.activePanel == ProActivePanel.NONE) 0.40f else 0.30f)
                        )
                        PreviewTransportBar(state = state, viewModel = viewModel)

                        ProCategoryTabsRow(
                            activeCategory = state.activeCategory,
                            onSelectCategory = { cat ->
                                viewModel.selectCategory(cat)
                                when (cat) {
                                    ProToolCategory.EFFECTS -> viewModel.openPanel(ProActivePanel.EFFECTS)
                                    ProToolCategory.AUDIO -> viewModel.openPanel(ProActivePanel.COLOUR_AUDIO)
                                    ProToolCategory.TEXT -> viewModel.openPanel(ProActivePanel.TEXT_EDITOR)
                                    ProToolCategory.GHOST -> viewModel.openPanel(ProActivePanel.GHOST_ASSIST)
                                    ProToolCategory.EDIT -> viewModel.openPanel(ProActivePanel.NONE)
                                }
                            }
                        )

                        if (state.activePanel != ProActivePanel.NONE) {
                            ProStudioActiveToolPanel(
                                state = state,
                                ghostAvailability = ghostAvailability,
                                voiceOverState = voiceOverState,
                                viewModel = viewModel,
                                onOpenGhostManagement = onOpenGhostManagement,
                                onDismiss = { viewModel.openPanel(ProActivePanel.NONE) },
                                modifier = Modifier.weight(0.70f)
                            )
                        } else {
                            ProStudioMultiTrackTimeline(
                                doc = doc,
                                playheadUs = state.playheadUs,
                                selectedVideoClipId = state.selectedVideoClip?.id,
                                selectedAudioClipId = state.selectedAudioClip?.id,
                                selectedTextOverlayId = state.selectedTextOverlayId,
                                zoomPxPerSec = state.timelineZoomPxPerSec,
                                snapEnabled = state.snapEnabled,
                                thumbnails = state.thumbnailsByAssetId,
                                waveforms = state.waveformsByAssetId,
                                onSeek = viewModel::seekToUs,
                                onDragEnded = viewModel::onTimelineDragEnded,
                                onSelectVideoClip = viewModel::selectVideoClip,
                                onSelectAudioClip = viewModel::selectAudioClip,
                                onSelectTextOverlay = viewModel::selectTextOverlay,
                                onAddVideoClick = {
                                    addVideoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                                },
                                onZoomIn = { viewModel.adjustZoom(1.25f) },
                                onZoomOut = { viewModel.adjustZoom(0.8f) },
                                onToggleSnap = viewModel::toggleSnap,
                                modifier = Modifier.weight(0.45f)
                            )
                            ProContextualActionDock(viewModel = viewModel, state = state)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProStudioVideoPreviewSurface(
    state: ProStudioUiState,
    viewModel: ProStudioViewModel,
    modifier: Modifier = Modifier
) {
    val doc = state.document ?: return
    val clip = state.selectedVideoClip
    val tf = clip?.transform

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black)
            .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (doc.videoClips.isEmpty()) {
            Text(
                text = "Tap '+' on timeline to import gameplay clips",
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianColors.TextMuted
            )
        } else {
            val player = viewModel.previewController.player
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(doc.aspectRatio.floatRatio.coerceIn(0.45f, 2.4f), matchHeightConstraintsFirst = true)
                    .graphicsLayer {
                        if (clip != null && !state.showBeforeAfterOriginal) {
                            rotationZ = clip.rotationDegrees + (tf?.rotationDegrees ?: 0f)
                            scaleX = (if (clip.flipHorizontal) -1f else 1f) * (tf?.scale ?: 1f)
                            scaleY = (if (clip.flipVertical) -1f else 1f) * (tf?.scale ?: 1f)
                            alpha = (tf?.opacity ?: 1f).coerceIn(0.05f, 1f)
                        }
                    }
            ) {
                if (player != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                this.player = player
                            }
                        },
                        update = { pv -> pv.player = player },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Live Text & Watermark Overlay Preview at current playhead
                doc.textOverlays
                    .filter { state.playheadUs in it.startUs..it.endUs }
                    .forEach { item ->
                        Text(
                            text = item.text,
                            color = Color(item.colorArgb.toInt()).copy(alpha = item.transform.opacity),
                            fontSize = item.fontSizeSp.coerceIn(12f, 36f).sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .align(if (item.isCaption) Alignment.BottomCenter else if (item.isWatermark) Alignment.BottomEnd else Alignment.Center)
                                .padding(10.dp)
                        )
                    }
            }
        }
    }
}

@Composable
private fun PreviewTransportBar(
    state: ProStudioUiState,
    viewModel: ProStudioViewModel
) {
    val totalUs = (state.document?.totalDurationUs ?: 0L).coerceAtLeast(1L)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = viewModel::togglePlayPause,
                modifier = Modifier
                    .size(44.dp)
                    .testTag("pro_play_pause_button")
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (state.isPlaying) "Pause" else "Play",
                    tint = ObsidianColors.IconPrimary
                )
            }
            Text(
                text = "${FormatUtils.formatDurationUs(state.playheadUs)} / ${FormatUtils.formatDurationUs(totalUs)}",
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = viewModel::toggleFullscreen,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(Icons.Outlined.Fullscreen, contentDescription = "Fullscreen preview", tint = ObsidianColors.IconPrimary)
            }
        }
        ObsidianSlider(
            value = (state.playheadUs.toFloat() / totalUs.toFloat()).coerceIn(0f, 1f),
            onValueChange = { viewModel.seekToUs((it * totalUs).toLong(), isDragging = true) },
            onValueChangeFinished = viewModel::onTimelineDragEnded
        )
    }
}

@Composable
private fun ProCategoryTabsRow(
    activeCategory: ProToolCategory,
    onSelectCategory: (ProToolCategory) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianColors.SurfaceCardMid)
            .border(1.dp, ObsidianColors.BevelSubtle, RoundedCornerShape(14.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ProToolCategory.entries.forEach { cat ->
            val selected = cat == activeCategory
            val icon = when (cat) {
                ProToolCategory.EDIT -> Icons.Outlined.ContentCut
                ProToolCategory.AUDIO -> Icons.Outlined.MusicNote
                ProToolCategory.EFFECTS -> Icons.Outlined.AutoAwesome
                ProToolCategory.TEXT -> Icons.Outlined.TextFields
                ProToolCategory.GHOST -> Icons.Outlined.AutoFixHigh
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) Color(0xFF2B1A0D) else Color.Transparent)
                    .border(
                        width = if (selected) 1.2.dp else 0.dp,
                        color = if (selected) ObsidianColors.OrangeBorder else Color.Transparent,
                        shape = RoundedCornerShape(10.dp)
                    )
                    .testTag("pro_cat_${cat.name.lowercase()}")
                    .obsidianPressable(onClick = { onSelectCategory(cat) })
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = cat.label,
                    tint = if (selected) ObsidianColors.OrangeBright else ObsidianColors.IconMuted,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = cat.label,
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp, fontSize = 10.5.sp),
                    color = if (selected) ObsidianColors.OrangeBright else ObsidianColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun ProContextualActionDock(
    viewModel: ProStudioViewModel,
    state: ProStudioUiState
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianColors.SurfaceDark)
            .border(1.dp, ObsidianColors.BevelSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        DockToolButton(Icons.Outlined.ContentCut, "Split", "tool_split") { viewModel.splitSelectedClip() }
        DockToolButton(Icons.Outlined.Tune, "Trim", "tool_trim") { viewModel.openPanel(ProActivePanel.TRIM) }
        DockToolButton(Icons.Outlined.Speed, "Speed", "tool_speed") { viewModel.openPanel(ProActivePanel.SPEED) }
        DockToolButton(Icons.Outlined.Crop, "Crop", "tool_crop") { viewModel.openPanel(ProActivePanel.CROP_TRANSFORM) }
        DockToolButton(Icons.Outlined.AutoFixHigh, "Colour", "tool_colour") { viewModel.openPanel(ProActivePanel.COLOUR_AUDIO) }
        DockToolButton(Icons.Outlined.Animation, "Keyframes", "tool_keyframes") { viewModel.openPanel(ProActivePanel.KEYFRAMES_MASK) }
        DockToolButton(Icons.Outlined.RotateRight, "Rotate", "tool_rotate") { viewModel.rotateSelectedClip() }
        DockToolButton(Icons.Outlined.Flip, "Flip", "tool_flip") { viewModel.flipSelectedClip(true) }
        DockToolButton(Icons.Outlined.ContentCopy, "Duplicate", "tool_duplicate") { viewModel.duplicateSelectedClip() }
        DockToolButton(Icons.Outlined.PhotoCamera, "Freeze", "tool_freeze") { viewModel.captureAndInsertFreezeFrame() }
        DockToolButton(Icons.Outlined.Replay, "Reverse", "tool_reverse") { viewModel.toggleReverseSelectedClip() }
        DockToolButton(Icons.Outlined.MergeType, "Merge", "tool_merge") { viewModel.mergeSelectedWithNext() }
        DockToolButton(Icons.Outlined.SwapHoriz, "Reorder", "tool_reorder") { viewModel.reorderSelectedClip(1) }
        DockToolButton(Icons.Outlined.GraphicEq, "Beat", "tool_beat") { viewModel.addManualBeatMarkerAtPlayhead() }
        DockToolButton(Icons.Outlined.DeleteOutline, "Delete", "tool_delete", isDestructive = true) { viewModel.deleteSelectedClip() }
    }
}

@Composable
private fun DockToolButton(
    icon: ImageVector,
    label: String,
    testTag: String,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .defaultMinSize(minWidth = 56.dp, minHeight = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .testTag(testTag)
            .obsidianPressable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (isDestructive) ObsidianColors.StatusError else ObsidianColors.IconPrimary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontSize = 10.sp),
            color = if (isDestructive) ObsidianColors.StatusError else ObsidianColors.TextSecondary
        )
    }
}

/**
 * Dedicated Export Screen matching 02_auto_and_pro_studios.png Bottom Row Panel 6.
 */
@Composable
fun ProStudioExportScreen(
    viewModel: ProStudioViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val exportState by viewModel.activeExport.collectAsStateWithLifecycle()
    val doc = state.document ?: return
    val settings = doc.exportSettings
    val caps = viewModel.deviceCapabilities
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var galleryMessage by remember { mutableStateOf<String?>(null) }

    val estimatedBytes = settings.estimateOutputBytes(doc.totalDurationUs)
    val comboSupported = caps.isExportCombinationSupported(
        settings.codec,
        settings.resolution,
        settings.frameRate,
        settings.aspectRatio
    )

    ObsidianScreenBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = ObsidianDimensions.MaxContentWidth)
                .align(Alignment.Center)
                .padding(horizontal = ObsidianDimensions.ScreenHorizontalPadding)
        ) {
            ObsidianTopBar(title = "Export", onBack = onBack)

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                item {
                    ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(doc.name, style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = "Duration: ${FormatUtils.formatDurationUs(doc.totalDurationUs)}  •  Estimated Output: ${FormatUtils.formatFileSize(estimatedBytes)}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Hardware Encoder (${settings.codec.label}): ${if (settings.codec == ExportCodec.HEVC) caps.hevc.encoderName ?: "Unavailable" else caps.h264.encoderName ?: "Default"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (comboSupported) ObsidianColors.StatusSuccess else ObsidianColors.StatusWarning
                            )
                        }
                    }
                }

                item {
                    ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Export Settings", style = MaterialTheme.typography.titleMedium)

                            Text("Resolution", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ExportResolution.entries.forEach { res ->
                                    ObsidianFilterPill(
                                        text = res.label,
                                        selected = settings.resolution == res,
                                        onClick = { viewModel.updateExportSettings(resolution = res) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Text("Frame Rate", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(24, 30, 60).forEach { fps ->
                                    ObsidianFilterPill(
                                        text = "$fps fps",
                                        selected = settings.frameRate == fps,
                                        onClick = { viewModel.updateExportSettings(frameRate = fps) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Text("Bitrate", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BitratePreset.entries.forEach { preset ->
                                    ObsidianFilterPill(
                                        text = preset.label,
                                        selected = settings.bitratePreset == preset,
                                        onClick = { viewModel.updateExportSettings(bitratePreset = preset) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Text("Format & Codec", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ExportCodec.entries.forEach { codec ->
                                    ObsidianFilterPill(
                                        text = codec.label,
                                        selected = settings.codec == codec,
                                        onClick = { viewModel.updateExportSettings(codec = codec) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Text("Aspect Ratio", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(AspectRatio.RATIO_16_9, AspectRatio.RATIO_9_16, AspectRatio.RATIO_1_1).forEach { ar ->
                                    ObsidianFilterPill(
                                        text = ar.label,
                                        selected = settings.aspectRatio == ar,
                                        onClick = { viewModel.updateExportSettings(aspectRatio = ar) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                if (!comboSupported) {
                    item {
                        Text(
                            text = "Selected codec/resolution/FPS exceeds this device's reported MediaCodec hardware capability. VYOMYN AI will not silently downgrade your requested output.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianColors.StatusWarning
                        )
                    }
                }

                if (exportState.isRunning || exportState.state != "IDLE") {
                    item {
                        ObsidianCard(modifier = Modifier.fillMaxWidth(), accentGlow = true) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Export Status: ${exportState.state}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = ObsidianColors.OrangeBright
                                )
                                if (exportState.isRunning) {
                                    LinearProgressIndicator(
                                        progress = { exportState.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = ObsidianColors.OrangeCore,
                                        trackColor = ObsidianColors.SurfaceElevated
                                    )
                                }
                                Text(exportState.statusMessage, style = MaterialTheme.typography.bodySmall)
                                exportState.errorMessage?.let { err ->
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusError)
                                }
                                exportState.warnings.forEach { w ->
                                    Text("Note: $w", style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusWarning)
                                }
                                val completedOutputPath = exportState.outputPath
                                if (exportState.state == "COMPLETED" && completedOutputPath != null) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        ObsidianSecondaryButton(
                                            text = "Save to Gallery",
                                            onClick = {
                                                scope.launch {
                                                    val res = ExportOutputValidator.saveToGalleryMediaStore(
                                                        context,
                                                        File(completedOutputPath),
                                                        doc.name
                                                    )
                                                    galleryMessage = if (res.isSuccess) "Saved to Movies/VYOMYN AI" else "Save failed: ${res.exceptionOrNull()?.message}"
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                            leadingContent = { Icon(Icons.Outlined.Download, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(16.dp)) }
                                        )
                                        ObsidianSecondaryButton(
                                            text = "Share",
                                            onClick = { FormatUtils.shareExportedVideo(context, completedOutputPath, doc.name) },
                                            modifier = Modifier.weight(1f),
                                            leadingContent = { Icon(Icons.Outlined.Share, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(16.dp)) }
                                        )
                                    }
                                    galleryMessage?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusSuccess)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (exportState.isRunning) {
                ObsidianSecondaryButton(
                    text = "Cancel Export",
                    destructive = true,
                    onClick = viewModel::cancelExport,
                    testTag = "pro_cancel_export_button",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp)
                )
            } else {
                ObsidianPrimaryButton(
                    text = "Export Video",
                    onClick = viewModel::startExport,
                    enabled = doc.videoClips.isNotEmpty() && !doc.hasMissingAssets,
                    testTag = "pro_start_export_button",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    trailingContent = {
                        Icon(Icons.Outlined.Download, contentDescription = null, tint = ObsidianColors.TextPrimary, modifier = Modifier.size(18.dp))
                    }
                )
            }
        }
    }
}
