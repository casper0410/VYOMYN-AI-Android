package com.vyomyn.ai.feature.autostudio

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianClapperboardArt
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianFilterPill
import com.vyomyn.ai.core.designsystem.ObsidianPrimaryButton
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.core.designsystem.ObsidianTopBar
import com.vyomyn.ai.core.designsystem.obsidianPressable
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.domain.model.MontageStyle
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.media.export.ExportOutputValidator
import com.vyomyn.ai.processing.jobs.ActiveExportUiState
import kotlinx.coroutines.launch
import java.io.File

/**
 * Auto Studio Landing matching 02_auto_and_pro_studios.png Panel 2.
 */
@Composable
fun AutoStudioLandingScreen(
    ghostAvailability: GhostAvailabilityState,
    onBack: () -> Unit,
    onStartMontage: () -> Unit,
    onOpenGhostManagement: () -> Unit
) {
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
            ObsidianTopBar(title = "Auto Studio", onBack = onBack)

            Spacer(modifier = Modifier.height(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ObsidianClapperboardArt(isProMode = false, size = 116.dp)
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Auto Studio",
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                    color = ObsidianColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Create highlight montages automatically with GHOST",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianColors.TextSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(22.dp))

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.Bolt,
                        title = "Auto Analysis",
                        subtitle = "Detects key gameplay moments when GHOST runtime is installed"
                    )
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.Layers,
                        title = "Smart Edit",
                        subtitle = "Non-destructive timeline cuts, transitions, and local music"
                    )
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.Tune,
                        title = "Custom Output",
                        subtitle = "Duration, style, and hardware-accelerated export"
                    )
                }

                if (ghostAvailability !is GhostAvailabilityState.Available) {
                    Spacer(modifier = Modifier.height(14.dp))
                    ObsidianCard(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onOpenGhostManagement,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Memory,
                                contentDescription = "GHOST Engine status",
                                tint = ObsidianColors.StatusWarning,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "GHOST runtime not installed. You can still import clips, configure drafts, open in Pro Studio, or export directly.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianColors.TextSecondary
                            )
                        }
                    }
                }
            }

            ObsidianPrimaryButton(
                text = "Create Montage",
                onClick = onStartMontage,
                testTag = "auto_create_montage_button",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                        contentDescription = null,
                        tint = ObsidianColors.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
        }
    }
}

/**
 * 4-Step Auto Studio Workflow matching 02_auto_and_pro_studios.png:
 * Step 1: Import Media -> Step 2: Configure Montage -> Step 3: Process & Highlight Review (truthful GHOST check) -> Step 4: Export Complete with real playable preview.
 */
@Composable
fun AutoStudioWorkflowScreen(
    viewModel: AutoStudioViewModel,
    onBack: () -> Unit,
    onOpenInProStudio: (String) -> Unit,
    onOpenProjects: () -> Unit,
    onOpenGhostManagement: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val ghostAvailability by viewModel.ghostAvailability.collectAsStateWithLifecycle()
    val activeExport by viewModel.activeExport.collectAsStateWithLifecycle()
    val lowBatteryWarning by viewModel.lowBatteryWarning.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showLowBatteryConfirm by remember { mutableStateOf(false) }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 12)
    ) { uris: List<Uri> ->
        viewModel.importVideoUris(uris)
    }

    val safVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        viewModel.importVideoUris(uris)
    }

    val safMusicPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.importMusicUri(it) }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.startDirectMedia3Export()
    }

    val launchExportWithGuards: () -> Unit = {
        if (lowBatteryWarning && !showLowBatteryConfirm) {
            showLowBatteryConfirm = true
        } else {
            showLowBatteryConfirm = false
            val needsNotifPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needsNotifPerm) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.startDirectMedia3Export()
            }
        }
    }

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
            ObsidianTopBar(
                title = "Auto Studio",
                onBack = {
                    if (state.step > 1 && !activeExport.isRunning) {
                        viewModel.goToStep(state.step - 1)
                    } else {
                        onBack()
                    }
                }
            )

            AutoStudioStepper(currentStep = state.step)
            Spacer(modifier = Modifier.height(16.dp))

            when (state.step) {
                1 -> AutoStepImport(
                    state = state,
                    onPickGallery = {
                        galleryPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                        )
                    },
                    onPickFiles = { safVideoPicker.launch(arrayOf("video/*")) },
                    onRemoveVideo = viewModel::removeVideo,
                    onClearAll = viewModel::clearAllVideos,
                    onNext = { viewModel.goToStep(2) },
                    modifier = Modifier.weight(1f)
                )
                2 -> AutoStepConfigure(
                    state = state,
                    onSelectStyle = viewModel::setStyle,
                    onSelectDuration = viewModel::setTargetDurationSec,
                    onPickMusic = { safMusicPicker.launch(arrayOf("audio/*")) },
                    onClearMusic = viewModel::clearMusic,
                    onSelectOutput = viewModel::setExportOutput,
                    onNext = { viewModel.goToStep(3) },
                    modifier = Modifier.weight(1f)
                )
                3 -> AutoStepProcessAndReview(
                    onScan = if (viewModel.canAnalyzeReplay) viewModel::toggleReplayScan else null,
                    state = state,
                    ghostAvailability = ghostAvailability,
                    showLowBatteryConfirm = showLowBatteryConfirm,
                    onDismissLowBattery = { showLowBatteryConfirm = false },
                    onMoveClip = viewModel::moveVideo,
                    onRemoveClip = viewModel::removeVideo,
                    onOpenGhostManagement = onOpenGhostManagement,
                    onOpenInProStudio = { viewModel.saveDraftAndOpenInPro(onOpenInProStudio) },
                    onDirectExport = launchExportWithGuards,
                    modifier = Modifier.weight(1f)
                )
                4 -> AutoStepExport(
                    state = state,
                    exportState = activeExport,
                    onCancel = viewModel::cancelExport,
                    onRetry = launchExportWithGuards,
                    onOpenProjects = onOpenProjects,
                    onOpenInPro = { state.savedProjectId?.let(onOpenInProStudio) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun AutoStudioStepper(currentStep: Int) {
    val labels = listOf("Import", "Configure", "Process", "Export")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        labels.forEachIndexed { idx, label ->
            val stepNum = idx + 1
            val isActive = stepNum == currentStep
            val isCompleted = stepNum < currentStep
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isActive -> ObsidianColors.OrangeCore
                                isCompleted -> Color(0xFF231D18)
                                else -> ObsidianColors.SurfaceCardMid
                            }
                        )
                        .border(
                            width = 1.dp,
                            color = if (isActive || isCompleted) ObsidianColors.OrangeBorder else ObsidianColors.BevelMid,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$stepNum",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = if (isActive) ObsidianColors.VoidBlack else ObsidianColors.TextPrimary
                        )
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 0.2.sp,
                        color = if (isActive) ObsidianColors.OrangeCore else ObsidianColors.TextSecondary
                    )
                )
            }
            if (idx < labels.lastIndex) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(bottom = 18.dp, start = 4.dp, end = 4.dp)
                        .height(1.2.dp)
                        .background(
                            if (stepNum < currentStep) ObsidianColors.OrangeCore else ObsidianColors.BevelMid
                        )
                )
            }
        }
    }
}

@Composable
private fun AutoStepImport(
    state: AutoStudioUiState,
    onPickGallery: () -> Unit,
    onPickFiles: () -> Unit,
    onRemoveVideo: (String) -> Unit,
    onClearAll: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "Import Media",
            style = MaterialTheme.typography.headlineSmall,
            color = ObsidianColors.TextPrimary
        )
        Text(
            text = "Select gameplay recordings from device storage",
            style = MaterialTheme.typography.bodyMedium,
            color = ObsidianColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(14.dp))

        ObsidianCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("auto_add_recordings_card"),
            onClick = onPickGallery,
            contentPadding = PaddingValues(vertical = 22.dp, horizontal = 16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudUpload,
                    contentDescription = "Add recordings",
                    tint = ObsidianColors.IconPrimary,
                    modifier = Modifier.size(34.dp)
                )
                Text("Add Recordings", style = MaterialTheme.typography.titleMedium)
                Text("(MP4 • MOV • 3GP)", style = MaterialTheme.typography.bodySmall)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ImportSourceTile(
                icon = Icons.Outlined.PhotoLibrary,
                label = "Gallery",
                onClick = onPickGallery,
                modifier = Modifier.weight(1f)
            )
            ImportSourceTile(
                icon = Icons.Outlined.FolderOpen,
                label = "Files (SAF)",
                onClick = onPickFiles,
                modifier = Modifier.weight(1f)
            )
        }

        if (state.isImporting) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = ObsidianColors.OrangeCore
                )
                Text("Inspecting local media metadata...", style = MaterialTheme.typography.bodySmall)
            }
        }

        state.importError?.let { err ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(text = err, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusError)
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Selected (${state.selectedVideos.size})",
                style = MaterialTheme.typography.titleSmall,
                color = ObsidianColors.TextPrimary
            )
            if (state.selectedVideos.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .obsidianPressable(onClick = onClearAll)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Clear All",
                        style = MaterialTheme.typography.labelLarge.copy(color = ObsidianColors.OrangeCore)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(state.selectedVideos, key = { _, item -> item.id }) { _, asset ->
                ObsidianCard(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = asset.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${FormatUtils.formatDurationUs(asset.durationUs)} • ${FormatUtils.formatFileSize(asset.sizeBytes)} • ${asset.width}x${asset.height}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        IconButton(onClick = { onRemoveVideo(asset.id) }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Remove clip",
                                tint = ObsidianColors.IconMuted
                            )
                        }
                    }
                }
            }
        }

        ObsidianPrimaryButton(
            text = "Next",
            onClick = onNext,
            enabled = state.selectedVideos.isNotEmpty(),
            testTag = "auto_step1_next",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 16.dp),
            trailingContent = {
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, tint = ObsidianColors.TextPrimary)
            }
        )
    }
}

@Composable
private fun AutoStepConfigure(
    state: AutoStudioUiState,
    onSelectStyle: (MontageStyle) -> Unit,
    onSelectDuration: (Int) -> Unit,
    onPickMusic: () -> Unit,
    onClearMusic: () -> Unit,
    onSelectOutput: (ExportResolution, Int) -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text("Configure Montage", style = MaterialTheme.typography.headlineSmall)
        Text("Set your edit preferences", style = MaterialTheme.typography.bodyMedium)
        Spacer(modifier = Modifier.height(14.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = ObsidianColors.IconPrimary)
                            Text("Montage Style", style = MaterialTheme.typography.titleMedium)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MontageStyle.entries.forEach { st ->
                                ObsidianFilterPill(
                                    text = st.label,
                                    selected = state.style == st,
                                    onClick = { onSelectStyle(st) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            item {
                ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Outlined.Schedule, contentDescription = null, tint = ObsidianColors.IconPrimary)
                            Text("Target Duration", style = MaterialTheme.typography.titleMedium)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(30 to "30s", 60 to "1 min", 120 to "2 min", 0 to "Full").forEach { (sec, lbl) ->
                                ObsidianFilterPill(
                                    text = lbl,
                                    selected = state.targetDurationSec == sec,
                                    onClick = { onSelectDuration(sec) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            item {
                ObsidianCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onPickMusic
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = ObsidianColors.IconPrimary)
                            Column {
                                Text("Local Music", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = state.selectedMusic?.displayName ?: "No Music — Tap to import local audio",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (state.selectedMusic != null) {
                            IconButton(onClick = onClearMusic, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Outlined.Close, contentDescription = "Remove music", tint = ObsidianColors.IconMuted)
                            }
                        }
                    }
                }
            }

            item {
                ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Outlined.Settings, contentDescription = null, tint = ObsidianColors.IconPrimary)
                            Text(
                                "Output: ${state.exportSettings.resolution.label} ${state.exportSettings.frameRate}fps",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                Triple("1080p 30fps", ExportResolution.FHD_1080, 30),
                                Triple("1080p 60fps", ExportResolution.FHD_1080, 60),
                                Triple("4K 30fps", ExportResolution.UHD_4K, 30)
                            ).forEach { (lbl, res, fps) ->
                                ObsidianFilterPill(
                                    text = lbl,
                                    selected = state.exportSettings.resolution == res && state.exportSettings.frameRate == fps,
                                    onClick = { onSelectOutput(res, fps) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }

        ObsidianPrimaryButton(
            text = "Next",
            onClick = onNext,
            testTag = "auto_step2_next",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 16.dp),
            trailingContent = {
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, tint = ObsidianColors.TextPrimary)
            }
        )
    }
}

@Composable
private fun AutoStepProcessAndReview(
    onScan: ((Boolean) -> Unit)?,
    state: AutoStudioUiState,
    ghostAvailability: GhostAvailabilityState,
    showLowBatteryConfirm: Boolean,
    onDismissLowBattery: () -> Unit,
    onMoveClip: (Int, Int) -> Unit,
    onRemoveClip: (String) -> Unit,
    onOpenGhostManagement: () -> Unit,
    onOpenInProStudio: () -> Unit,
    onDirectExport: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        ObsidianCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("auto_ghost_status_card"),
            warmHighlight = false,
            accentGlow = true
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = "GHOST Engine status",
                        tint = ObsidianColors.OrangeCore
                    )
                    Text(
                        text = when (ghostAvailability) {
                            is GhostAvailabilityState.Available -> "GHOST Engine Ready"
                            is GhostAvailabilityState.Incompatible -> "GHOST Runtime Incompatible"
                            is GhostAvailabilityState.Unavailable -> if (onScan == null) "GHOST Intelligence Unavailable" else "GHOST · Debug analysis"
                            GhostAvailabilityState.Checking -> "Checking GHOST Runtime..."
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Text(
                    text = when (ghostAvailability) {
                        is GhostAvailabilityState.Unavailable ->
                            if (onScan != null) state.scanMessage ?:
                                "One immersive 2400 × 1080 replay, same player throughout. Review only. No automatic edits."
                            else "Automated gameplay analysis and AI highlight detection require the independent GHOST on-device engine, which is not installed yet. Your clips and configuration are preserved below — open in Pro Studio for full manual editing or export the ordered sequence directly."
                        is GhostAvailabilityState.Incompatible -> ghostAvailability.reason
                        is GhostAvailabilityState.Available -> "GHOST runtime ${ghostAvailability.runtimeVersion} verified."
                        GhostAvailabilityState.Checking -> "Inspecting local app-private GHOST storage."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ObsidianColors.TextSecondary
                )
                if (onScan != null) {
                    var confirm by remember { mutableStateOf(false) }
                    if (confirm) {
                        var adaptive by remember { mutableStateOf(false) }
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text("Check replay layout") },
                            text = {
                                Column {
                                    Text("Continue only for a single player in immersive mode throughout, with no seeks or player switches.")
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        androidx.compose.material3.Checkbox(adaptive, { adaptive = it })
                                        Text("Experimental adaptive review")
                                    }
                                }
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = { confirm = false; onScan(adaptive) }) {
                                    Text("Confirm and scan")
                                }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = { confirm = false }) { Text("Cancel") }
                            }
                        )
                    }
                    ObsidianSecondaryButton(
                        text = if (state.scanning) "Cancel analysis" else "Analyze single-player replay",
                        onClick = { if (state.scanning) onScan(false) else confirm = true },
                        enabled = state.scanning || state.selectedVideos.size == 1,
                        testTag = "auto_replay_analysis",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ObsidianSecondaryButton(
                    text = "Inspect GHOST Engine Status",
                    onClick = onOpenGhostManagement,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (showLowBatteryConfirm) {
            Spacer(modifier = Modifier.height(10.dp))
            ObsidianCard(modifier = Modifier.fillMaxWidth(), accentGlow = true) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Low Battery Warning (< 15% Unplugged)",
                        style = MaterialTheme.typography.titleSmall,
                        color = ObsidianColors.StatusWarning
                    )
                    Text(
                        text = "Continue hardware export on low battery?",
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianColors.TextSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ObsidianSecondaryButton("Cancel", onClick = onDismissLowBattery, modifier = Modifier.weight(1f))
                        ObsidianPrimaryButton("Export Anyway", onClick = onDirectExport, modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Clip Order & Review (${state.selectedVideos.size})",
            style = MaterialTheme.typography.titleSmall
        )
        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(state.selectedVideos, key = { _, item -> item.id }) { idx, clip ->
                ObsidianCard(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${idx + 1}",
                            style = MaterialTheme.typography.titleSmall,
                            color = ObsidianColors.OrangeCore,
                            modifier = Modifier.width(24.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = clip.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = FormatUtils.formatDurationUs(clip.durationUs),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        IconButton(onClick = { onMoveClip(idx, -1) }, enabled = idx > 0, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "Move clip up", tint = ObsidianColors.IconPrimary)
                        }
                        IconButton(onClick = { onMoveClip(idx, 1) }, enabled = idx < state.selectedVideos.lastIndex, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Move clip down", tint = ObsidianColors.IconPrimary)
                        }
                        IconButton(enabled = !state.scanning, onClick = { onRemoveClip(clip.id) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Remove clip", tint = ObsidianColors.IconMuted)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        ObsidianPrimaryButton(
            text = "Save Draft & Open in Pro Studio",
            onClick = onOpenInProStudio,
            enabled = !state.scanning && state.selectedVideos.isNotEmpty(),
            testTag = "auto_open_in_pro_button",
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(8.dp))
        ObsidianSecondaryButton(
            text = "Export Selected Clips Directly (Media3)",
            onClick = onDirectExport,
            enabled = !state.scanning && state.selectedVideos.isNotEmpty(),
            testTag = "auto_direct_export_button",
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp)
        )
    }
}

@Composable
private fun AutoStepExport(
    state: AutoStudioUiState,
    exportState: ActiveExportUiState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onOpenProjects: () -> Unit,
    onOpenInPro: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var savedGalleryMsg by remember { mutableStateOf<String?>(null) }
    var shareErrorMsg by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (exportState.isRunning) {
            Spacer(modifier = Modifier.height(24.dp))
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(168.dp)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawArc(
                        color = Color(0xFF22242B),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(ObsidianColors.OrangeDeep, ObsidianColors.OrangeBright, ObsidianColors.OrangeCore)
                        ),
                        startAngle = -90f,
                        sweepAngle = 360f * exportState.progress.coerceIn(0.02f, 1f),
                        useCenter = false,
                        style = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
                Text(
                    text = "${(exportState.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ObsidianColors.TextPrimary
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
            Text("Exporting Montage", style = MaterialTheme.typography.headlineSmall)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = exportState.statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.weight(1f))
            ObsidianSecondaryButton(
                text = "Cancel Export",
                onClick = onCancel,
                destructive = true,
                testTag = "auto_cancel_export_button",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            )
        } else if (exportState.state == "COMPLETED" && exportState.outputPath != null) {
            val completedFile = File(exportState.outputPath)
            val previewPlayer = remember(context, exportState.outputPath) {
                if (completedFile.exists()) {
                    runCatching {
                        ExoPlayer.Builder(context).build().apply {
                            setMediaItem(MediaItem.fromUri(Uri.fromFile(completedFile)))
                            prepare()
                            playWhenReady = false
                        }
                    }.getOrNull()
                } else null
            }
            DisposableEffect(previewPlayer) {
                onDispose { previewPlayer?.release() }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1F1915))
                    .border(2.dp, ObsidianColors.OrangeCore, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Check, contentDescription = "Export complete", tint = ObsidianColors.OrangeBright, modifier = Modifier.size(28.dp))
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text("Export Complete!", style = MaterialTheme.typography.headlineSmall)
            Text("Your montage has been validated and saved.", style = MaterialTheme.typography.bodyMedium)
            Spacer(modifier = Modifier.height(12.dp))

            if (previewPlayer != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black)
                        .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(14.dp))
                ) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = true
                                player = previewPlayer
                            }
                        },
                        update = { pv -> pv.player = previewPlayer },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val (w, h) = state.exportSettings.aspectRatio.resolveDimensions(state.exportSettings.resolution.shortEdge)
                    ExportSpecRow("Resolution", "${state.exportSettings.resolution.label} (${w}x${h})")
                    ExportSpecRow("Frame Rate", "${state.exportSettings.frameRate} fps")
                    ExportSpecRow("Verified Size", FormatUtils.formatFileSize(exportState.outputSizeBytes))
                }
            }

            savedGalleryMsg?.let { msg ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusSuccess)
            }
            shareErrorMsg?.let { msg ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusError)
            }

            Spacer(modifier = Modifier.weight(1f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ObsidianSecondaryButton(
                    text = "Share",
                    onClick = {
                        val res = FormatUtils.shareExportedVideo(context, exportState.outputPath, "VYOMYN Montage")
                        shareErrorMsg = if (res.isFailure) res.exceptionOrNull()?.message else null
                    },
                    modifier = Modifier.weight(1f),
                    leadingContent = { Icon(Icons.Outlined.Share, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(18.dp)) }
                )
                ObsidianSecondaryButton(
                    text = "Save",
                    onClick = {
                        scope.launch {
                            val res = ExportOutputValidator.saveToGalleryMediaStore(
                                context,
                                completedFile,
                                "VYOMYN_Montage"
                            )
                            savedGalleryMsg = if (res.isSuccess) "Saved to Movies/VYOMYN AI" else "Save failed: ${res.exceptionOrNull()?.message}"
                        }
                    },
                    modifier = Modifier.weight(1f),
                    leadingContent = { Icon(Icons.Outlined.Download, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(18.dp)) }
                )
                ObsidianSecondaryButton(
                    text = "Projects",
                    onClick = onOpenProjects,
                    modifier = Modifier.weight(1f),
                    leadingContent = { Icon(Icons.Outlined.Folder, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(18.dp)) }
                )
            }
            ObsidianPrimaryButton(
                text = "Open in Pro Studio",
                onClick = onOpenInPro,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            )
        } else {
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = if (exportState.state == "CANCELLED") "Export Cancelled" else "Export Stopped",
                style = MaterialTheme.typography.headlineSmall
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = exportState.errorMessage ?: exportState.statusMessage.ifBlank { "No active export running." },
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianColors.StatusWarning,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.weight(1f))
            ObsidianPrimaryButton(
                text = "Retry Export",
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun ExportSpecRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = ObsidianColors.TextSecondary)
        Text(value, style = MaterialTheme.typography.titleSmall, color = ObsidianColors.TextPrimary)
    }
}

@Composable
private fun ImportSourceTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ObsidianCard(
        modifier = modifier,
        onClick = onClick,
        contentPadding = PaddingValues(vertical = 14.dp, horizontal = 10.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = label, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(22.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun StudioFeatureRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    ObsidianCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(icon, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
