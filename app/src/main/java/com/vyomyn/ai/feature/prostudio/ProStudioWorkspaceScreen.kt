package com.vyomyn.ai.feature.prostudio

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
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
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Speed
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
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
import com.vyomyn.ai.core.performance.CodecSupportVerdict
import com.vyomyn.ai.data.repository.SaveState
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.BitratePreset
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.media.export.ExportOutputValidator
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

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
    var colourAudioSubTab by remember { mutableIntStateOf(0) } // 0 = Colour, 1 = Audio

    LaunchedEffect(projectId) {
        viewModel.openProjectIfNeeded(projectId)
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
                        .size(48.dp)
                ) {
                    Icon(Icons.Outlined.FullscreenExit, contentDescription = "Exit fullscreen", tint = Color.White)
                }
            }
            return@ObsidianScreenBackground
        }

        val handleSelectCategory: (ProToolCategory) -> Unit = { cat ->
            viewModel.selectCategory(cat)
            when (cat) {
                ProToolCategory.EFFECTS -> viewModel.openPanel(ProActivePanel.EFFECTS)
                ProToolCategory.AUDIO -> {
                    colourAudioSubTab = 1 // Audio tab opens directly on Audio controls (V2)
                    viewModel.openPanel(ProActivePanel.COLOUR_AUDIO)
                }
                ProToolCategory.TEXT -> viewModel.openPanel(ProActivePanel.TEXT_EDITOR)
                ProToolCategory.GHOST -> viewModel.openPanel(ProActivePanel.GHOST_ASSIST)
                ProToolCategory.EDIT -> viewModel.openPanel(ProActivePanel.NONE)
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            val isLandscape = maxWidth > maxHeight && maxWidth >= 600.dp

            Column(modifier = Modifier.fillMaxSize()) {
                // Top Workspace Bar matching 02_auto_and_pro_studios.png: Back, Title + Save indicator, Undo, Redo, Export
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            viewModel.flushOnExit()
                            onBack()
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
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
                            SaveState.Idle -> if (!state.autosaveEnabled) {
                                "Manual Save • Rev ${doc.revision} • ${doc.aspectRatio.label}"
                            } else {
                                "Rev ${doc.revision} • ${doc.aspectRatio.label}"
                            }
                        }
                        Text(
                            text = saveText,
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                            color = if (saveState is SaveState.Failed) ObsidianColors.StatusError else ObsidianColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!state.autosaveEnabled) {
                        IconButton(
                            onClick = viewModel::saveNow,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("pro_manual_save_button")
                        ) {
                            Icon(Icons.Outlined.Save, contentDescription = "Save project", tint = ObsidianColors.OrangeBright)
                        }
                    }
                    IconButton(
                        onClick = viewModel::undo,
                        enabled = state.canUndo,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("pro_undo_button")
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
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("pro_redo_button")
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
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1F1915))
                            .border(1.2.dp, ObsidianColors.OrangeBorder, RoundedCornerShape(10.dp))
                            .testTag("pro_export_button")
                            .obsidianPressable(onClick = onOpenExport)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Outlined.IosShare,
                            contentDescription = "Export project",
                            tint = ObsidianColors.OrangeBright,
                            modifier = Modifier.size(20.dp)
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
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 40.dp)
                                .obsidianPressable(onClick = viewModel::clearNotice)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Dismiss", style = MaterialTheme.typography.labelSmall, color = ObsidianColors.TextMuted)
                        }
                    }
                }

                if (isLandscape) {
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
                                onSelectCategory = handleSelectCategory
                            )
                            if (state.activePanel != ProActivePanel.NONE) {
                                ProStudioActiveToolPanel(
                                    state = state,
                                    ghostAvailability = ghostAvailability,
                                    voiceOverState = voiceOverState,
                                    viewModel = viewModel,
                                    initialColourAudioTab = colourAudioSubTab,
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
                                ProContextualActionDock(
                                    viewModel = viewModel,
                                    onOpenColour = {
                                        colourAudioSubTab = 0
                                        viewModel.openPanel(ProActivePanel.COLOUR_AUDIO)
                                    }
                                )
                            }
                        }
                    }
                } else {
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
                            onSelectCategory = handleSelectCategory
                        )

                        if (state.activePanel != ProActivePanel.NONE) {
                            ProStudioActiveToolPanel(
                                state = state,
                                ghostAvailability = ghostAvailability,
                                voiceOverState = voiceOverState,
                                viewModel = viewModel,
                                initialColourAudioTab = colourAudioSubTab,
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
                            ProContextualActionDock(
                                viewModel = viewModel,
                                onOpenColour = {
                                    colourAudioSubTab = 0
                                    viewModel.openPanel(ProActivePanel.COLOUR_AUDIO)
                                }
                            )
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

                doc.textOverlays
                    .filter { state.playheadUs in it.startUs..it.endUs }
                    .sortedBy { it.zOrder }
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
            if (state.activeProxyAssetIds.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xB8000000))
                        .border(0.8.dp, ObsidianColors.BevelMid, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "720p Proxy Preview (Full Quality on Export)",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                        color = ObsidianColors.TextSecondary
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
                    .size(48.dp)
                    .testTag("pro_play_pause_button")
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (state.isPlaying) "Pause" else "Play",
                    tint = ObsidianColors.IconPrimary
                )
            }
            IconButton(
                onClick = { viewModel.stepFrame(-1) },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("pro_step_prev_frame")
            ) {
                Icon(Icons.Outlined.SkipPrevious, contentDescription = "Previous frame", tint = ObsidianColors.IconPrimary, modifier = Modifier.size(20.dp))
            }
            IconButton(
                onClick = { viewModel.stepFrame(1) },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("pro_step_next_frame")
            ) {
                Icon(Icons.Outlined.SkipNext, contentDescription = "Next frame", tint = ObsidianColors.IconPrimary, modifier = Modifier.size(20.dp))
            }
            Text(
                text = "${FormatUtils.formatPreciseTimeUs(state.playheadUs)} / ${FormatUtils.formatDurationUs(totalUs)}",
                style = MaterialTheme.typography.bodySmall,
                color = ObsidianColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = viewModel::toggleFullscreen,
                modifier = Modifier.size(48.dp)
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
                    .background(if (selected) Color(0xFF231D18) else Color.Transparent)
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
    onOpenColour: () -> Unit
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
        DockToolButton(Icons.Outlined.AutoFixHigh, "Colour", "tool_colour", onClick = onOpenColour)
        DockToolButton(Icons.Outlined.Animation, "Keyframes", "tool_keyframes") { viewModel.openPanel(ProActivePanel.KEYFRAMES_MASK) }
        DockToolButton(Icons.Outlined.RotateRight, "Rotate", "tool_rotate") { viewModel.rotateSelectedClip() }
        DockToolButton(Icons.Outlined.Flip, "Flip", "tool_flip") { viewModel.flipSelectedClip(true) }
        DockToolButton(Icons.Outlined.ContentCopy, "Duplicate", "tool_duplicate") { viewModel.duplicateSelectedClip() }
        DockToolButton(Icons.Outlined.PhotoCamera, "Freeze", "tool_freeze") { viewModel.captureAndInsertFreezeFrame() }
        DockToolButton(Icons.Outlined.Replay, "Reverse", "tool_reverse") { viewModel.toggleReverseSelectedClip() }
        DockToolButton(Icons.Outlined.MergeType, "Merge", "tool_merge") { viewModel.mergeSelectedWithNext() }
        DockToolButton(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Move L", "tool_reorder_left") { viewModel.reorderSelectedClip(-1) }
        DockToolButton(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Move R", "tool_reorder_right") { viewModel.reorderSelectedClip(1) }
        DockToolButton(Icons.Outlined.GraphicEq, "Beat", "tool_beat") { viewModel.addManualBeatMarkerAtPlayhead() }
        DockToolButton(Icons.Outlined.DeleteOutline, "Delete", "tool_delete", isDestructive = true) { viewModel.deleteActiveSelection() }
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
 * Dedicated Export Screen matching 02_auto_and_pro_studios.png Bottom Row Panel 6:
 * - Independently loads project by projectId (M1)
 * - Project preview thumbnail card at top (V2)
 * - All 5 aspect ratios, resolutions, FPS, codecs, preset & custom bitrates (X1, X2)
 * - Live exact MediaCodec hardware capability verdict (X3)
 * - Low-battery export warning confirmation (P3)
 * - Project-scoped export progress & separate notice if another project is exporting (C3)
 * - Revision-labeled export history & truthful Share/Gallery Result handling (C1, X5)
 */
@Composable
fun ProStudioExportScreen(
    projectId: String,
    viewModel: ProStudioViewModel,
    onBack: () -> Unit
) {
    LaunchedEffect(projectId) {
        viewModel.openProjectIfNeeded(projectId)
    }

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val exportState by viewModel.activeExport.collectAsStateWithLifecycle()
    val globalActive by viewModel.globalActiveExport.collectAsStateWithLifecycle()
    val exportHistory by viewModel.exportHistory.collectAsStateWithLifecycle()
    val lowBatteryWarning by viewModel.lowBatteryWarning.collectAsStateWithLifecycle()
    val caps by viewModel.deviceCapabilitiesFlow.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var galleryMessage by remember { mutableStateOf<String?>(null) }
    var shareMessage by remember { mutableStateOf<String?>(null) }
    var showLowBatteryConfirm by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.startExport()
    }

    val triggerExportWithGuards: () -> Unit = {
        if (lowBatteryWarning && !showLowBatteryConfirm) {
            showLowBatteryConfirm = true
        } else {
            showLowBatteryConfirm = false
            val needsNotifPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needsNotifPerm) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.startExport()
            }
        }
    }

    ObsidianScreenBackground {
        val doc = state.document
        if (state.isLoading || doc == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = ObsidianColors.OrangeCore)
            }
            return@ObsidianScreenBackground
        }

        val settings = doc.exportSettings
        val (outW, outH) = settings.aspectRatio.resolveDimensions(settings.resolution.shortEdge)
        val estimatedBytes = settings.estimateOutputBytes(doc.totalDurationUs)
        val verdict = caps.evaluateExportConfiguration(settings)
        val isSupported = verdict == CodecSupportVerdict.HARDWARE_SUPPORTED || verdict == CodecSupportVerdict.SOFTWARE_ONLY
        val previewBmp = doc.videoClips.firstOrNull()?.let { state.thumbnailsByAssetId[it.assetId] }
        val otherProjectRunning = globalActive != null && globalActive?.projectId != doc.id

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
                // Visual Preview Card matching 02_auto_and_pro_studios.png Export panel
                item {
                    ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(152.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.Black),
                                contentAlignment = Alignment.Center
                            ) {
                                if (previewBmp != null) {
                                    Image(
                                        bitmap = previewBmp.asImageBitmap(),
                                        contentDescription = "Export video preview",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = "$outW × $outH • ${settings.frameRate} fps",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = ObsidianColors.TextMuted
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(8.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xC0000000))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = "${outW}×${outH} • ${settings.aspectRatio.label}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ObsidianColors.TextPrimary
                                    )
                                }
                            }
                            Text(doc.name, style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = "Duration: ${FormatUtils.formatDurationUs(doc.totalDurationUs)}  •  Estimated Output: ${FormatUtils.formatFileSize(estimatedBytes)}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            val capColor = when (verdict) {
                                CodecSupportVerdict.HARDWARE_SUPPORTED -> ObsidianColors.StatusSuccess
                                CodecSupportVerdict.SOFTWARE_ONLY, CodecSupportVerdict.UNKNOWN_RUNTIME -> ObsidianColors.StatusWarning
                                CodecSupportVerdict.UNSUPPORTED -> ObsidianColors.StatusError
                            }
                            val encoderName = if (settings.codec == ExportCodec.HEVC) {
                                caps.hevc.encoderName ?: "Unavailable"
                            } else {
                                caps.h264.encoderName ?: "Unavailable"
                            }
                            Text(
                                text = "Encoder (${settings.codec.label}): $encoderName • ${verdict.name.replace('_', ' ')}",
                                style = MaterialTheme.typography.bodySmall,
                                color = capColor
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
                                        selected = settings.bitratePreset == preset && settings.customBitrateMbps == null,
                                        onClick = {
                                            viewModel.updateExportSettings(
                                                bitratePreset = preset,
                                                clearCustomBitrate = true
                                            )
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            val effectiveMbps = (settings.effectiveVideoBitrateBps() / 1_000_000f).coerceIn(2f, 80f)
                            Column {
                                Text(
                                    text = if (settings.customBitrateMbps != null) {
                                        "Custom Bitrate: ${settings.customBitrateMbps.roundToInt()} Mbps"
                                    } else {
                                        "Target Bitrate: ${effectiveMbps.roundToInt()} Mbps (drag to set custom)"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ObsidianColors.TextSecondary
                                )
                                ObsidianSlider(
                                    value = effectiveMbps,
                                    valueRange = 2f..80f,
                                    onValueChange = { mbps ->
                                        viewModel.updateExportSettings(customBitrateMbps = mbps.roundToInt().toFloat())
                                    }
                                )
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
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(AspectRatio.RATIO_4_5, AspectRatio.RATIO_21_9).forEach { ar ->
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

                if (!isSupported) {
                    item {
                        Text(
                            text = "Selected codec/resolution/FPS/bitrate exceeds this device's reported MediaCodec capability (${verdict.name}). VYOMYN Studio will not silently downgrade your requested output.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianColors.StatusError
                        )
                    }
                }

                if (otherProjectRunning) {
                    item {
                        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Another project export is currently running. Wait for it to finish or cancel it before starting a new export.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianColors.StatusWarning
                            )
                        }
                    }
                }

                if (showLowBatteryConfirm) {
                    item {
                        ObsidianCard(modifier = Modifier.fillMaxWidth(), accentGlow = true) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Low Battery Warning (< 15% Unplugged)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = ObsidianColors.StatusWarning
                                )
                                Text(
                                    text = "Battery is low and unplugged. Hardware video export may drain remaining power rapidly. Continue anyway?",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianColors.TextSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ObsidianSecondaryButton(
                                        text = "Cancel",
                                        onClick = { showLowBatteryConfirm = false },
                                        modifier = Modifier.weight(1f)
                                    )
                                    ObsidianPrimaryButton(
                                        text = "Export Anyway",
                                        onClick = triggerExportWithGuards,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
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
                                    val measured = exportState.measuredStage
                                    if (measured == null) LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth(), color = ObsidianColors.OrangeCore
                                    ) else LinearProgressIndicator(
                                        progress = { measured },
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
                                                    galleryMessage = if (res.isSuccess) {
                                                        "Saved to Movies/VYOMYN Studio"
                                                    } else {
                                                        "Save failed: ${res.exceptionOrNull()?.message}"
                                                    }
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                            leadingContent = { Icon(Icons.Outlined.Download, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(16.dp)) }
                                        )
                                        ObsidianSecondaryButton(
                                            text = "Share",
                                            onClick = {
                                                val res = FormatUtils.shareExportedVideo(context, completedOutputPath, doc.name)
                                                shareMessage = if (res.isFailure) {
                                                    res.exceptionOrNull()?.message ?: "Unable to share exported video."
                                                } else {
                                                    null
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                            leadingContent = { Icon(Icons.Outlined.Share, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(16.dp)) }
                                        )
                                    }
                                }
                                galleryMessage?.let { msg ->
                                    Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusInfo)
                                }
                                shareMessage?.let { msg ->
                                    Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusError)
                                }
                            }
                        }
                    }
                }

                if (exportHistory.isNotEmpty()) {
                    item {
                        Text("Revision Export History", style = MaterialTheme.typography.titleMedium)
                    }
                    items(exportHistory.take(5), key = { it.exportId }) { record ->
                        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Rev ${record.pinnedRevision} • ${record.width}×${record.height} • ${record.fps}fps",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ObsidianColors.TextPrimary
                                    )
                                    Text(
                                        text = "${FormatUtils.formatDateMs(record.createdAtMs)} • ${FormatUtils.formatFileSize(record.fileSizeBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ObsidianColors.TextSecondary
                                    )
                                }
                                ObsidianSecondaryButton(
                                    text = "Share",
                                    onClick = {
                                        val res = FormatUtils.shareExportedVideo(context, record.outputPath, "${doc.name}_rev${record.pinnedRevision}")
                                        if (res.isFailure) {
                                            shareMessage = res.exceptionOrNull()?.message
                                        }
                                    }
                                )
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
                    onClick = triggerExportWithGuards,
                    enabled = !otherProjectRunning && doc.videoClips.isNotEmpty(),
                    testTag = "pro_start_export_button",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp)
                )
            }
        }
    }
}
