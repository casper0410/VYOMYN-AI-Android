package com.vyomyn.ai.feature.autostudio

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.ghost.api.CounterChange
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
    var v1Open by remember { mutableStateOf(false) }
    if(v1Open && com.vyomyn.ai.BuildConfig.DEBUG && com.vyomyn.ai.BuildConfig.DEVICE_DIAGNOSTICS) {
        val application=LocalContext.current.applicationContext as com.vyomyn.ai.VyomynApplication
        var busy by remember { mutableStateOf(false) }
        BackHandler { if(!busy)v1Open=false }
        ObsidianScreenBackground {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal=16.dp)) {
                ObsidianTopBar(title="GHOST V1",onBack={if(!busy)v1Open=false})
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical=12.dp)) {
                    com.vyomyn.ai.feature.diagnostics.V1ScanPanel(application.container){busy=it}
                }
            }
        }
        return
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
                        subtitle = "Single-player CODM replay analysis"
                    )
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.Layers,
                        title = "Smart Edit",
                        subtitle = "Chronological highlights and optional music"
                    )
                    StudioFeatureRowCard(
                        icon = Icons.Outlined.Tune,
                        title = "Custom Output",
                        subtitle = "Preview before hardware-accelerated export"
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
                                text = "Check GHOST Engine features available in this build.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianColors.TextSecondary
                            )
                        }
                    }
                }
            }

            if(com.vyomyn.ai.BuildConfig.DEBUG && com.vyomyn.ai.BuildConfig.DEVICE_DIAGNOSTICS) {
                ObsidianPrimaryButton(text="GHOST V1 · Device test",onClick={v1Open=true},
                    modifier=Modifier.fillMaxWidth().padding(bottom=8.dp))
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

@Composable
fun AutoStudioWorkflowScreen(
    viewModel: AutoStudioViewModel,
    onBack: () -> Unit,
    onOpenInProStudio: (String) -> Unit,
    onOpenProjects: () -> Unit,
    onOpenGhostManagement: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.resumePreview()
        onStopOrDispose { viewModel.stopForegroundWork() }
    }
    BackHandler { viewModel.back(onBack) }
    val activeExport by viewModel.activeExport.collectAsStateWithLifecycle()
    val lowBatteryWarning by viewModel.lowBatteryWarning.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showLowBatteryConfirm by remember { mutableStateOf(false) }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let(viewModel::importVideo)
    }

    val safVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let(viewModel::importVideo)
    }

    val safMusicPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { viewModel.importMusicUri(it) }
    }

    val gemmaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let(viewModel::importGemma)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.startDirectMedia3Export()
    }

    fun requestExport() {
        showLowBatteryConfirm = false
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else viewModel.startDirectMedia3Export()
    }
    if (state.calibrationOpen) state.selectedVideos.singleOrNull()?.let { asset ->
        ReplayCalibrationDialog(asset, state, viewModel)
    }
    if (showLowBatteryConfirm) AlertDialog(
        onDismissRequest = { showLowBatteryConfirm = false },
        title = { Text("Low battery") },
        text = { Text("Connect power before a long export if possible.") },
        confirmButton = { TextButton(onClick = ::requestExport) { Text("Export") } },
        dismissButton = { TextButton(onClick = { showLowBatteryConfirm = false }) { Text("Cancel") } }
    )
    val launchExportWithGuards: () -> Unit = {
        if (lowBatteryWarning) showLowBatteryConfirm = true else requestExport()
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
                onBack = { viewModel.back(onBack) }
            )
            if (state.restoring) {
                CircularProgressIndicator(color = ObsidianColors.OrangeCore)
                return@Column
            }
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
                    onCalibrate = if (viewModel.canCalibrateReplay) viewModel::openCalibration else null,
                    onLockPlayer = viewModel::lockReplayPlayer,
                    onRemoveVideo = { viewModel.clearAllVideos() },
                    onNext = viewModel::next,
                    modifier = Modifier.weight(1f)
                )
                2 -> AutoStepConfigure(
                    state = state,
                    onPickMusic = { safMusicPicker.launch(arrayOf("audio/*")) },
                    onClearMusic = viewModel::clearMusic,
                    onPickGemma = { gemmaPicker.launch(arrayOf("*/*")) },
                    onSelectOutput = viewModel::setExportOutput,
                    onSelectAspectRatio = viewModel::setExportAspectRatio,
                    onSelectMode = viewModel::selectMode,
                    onNext = if (viewModel.canAnalyzeReplay) viewModel::analyze else onOpenGhostManagement,
                    enabled = viewModel.canAnalyzeReplay,
                    modifier = Modifier.weight(1f)
                )
                3 -> MontageReview(state, viewModel, launchExportWithGuards, onOpenInProStudio, onOpenProjects)
                4 -> AutoStepExport(
                    state = state,
                    exportState = activeExport,
                    onCancel = viewModel::cancelExport,
                    onRetry = launchExportWithGuards,
                    onReturnPreview = { viewModel.usePlan {} },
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
    val labels = listOf("Import", "Music", "Montage", "Export")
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
    onCalibrate: (() -> Unit)?,
    onLockPlayer: () -> Unit,
    onRemoveVideo: (String) -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Import Match Replay", style = MaterialTheme.typography.headlineSmall)
        Text("Choose a continuous CODM Match Replay. For Search & Destroy, lock your player before continuing.")
        val video = state.selectedVideos.singleOrNull()
        if (state.isImporting) CircularProgressIndicator(color = ObsidianColors.OrangeCore)
        else if (video == null) {
            ObsidianPrimaryButton("Choose gameplay", onPickGallery, Modifier.fillMaxWidth())
            ObsidianSecondaryButton("Browse files", onPickFiles, Modifier.fillMaxWidth())
        } else {
            ObsidianCard(Modifier.fillMaxWidth()) {
                Column {
                    Text(video.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(FormatUtils.formatDurationUs(video.durationUs), color = ObsidianColors.OrangeBright)
                    TextButton(onClick = { onRemoveVideo(video.id) }) { Text("Remove") }
                }
            }
            if (onCalibrate != null) {
                if (state.calibrating) Text("Checking saved HUD placements…")
                else TextButton(onClick = onCalibrate) {
                    Text(state.replayProfile?.let { if (it.povRegion != null) "Player POV locked · recalibrate" else "Calibrate HUD / lock SnD player" } ?: "Calibrate kill counter / SnD player")
                }
                if (!state.calibrationOpen) state.calibrationMessage?.let { Text(it, color = ObsidianColors.StatusWarning) }
            }
            val playerLocked = state.replayProfile?.povRegion != null
            ObsidianPrimaryButton(
                if (onCalibrate == null || playerLocked) "Continue" else "Continue with HP / Respawn",
                onNext, Modifier.fillMaxWidth(), enabled = !state.calibrating, testTag = "auto_step1_next"
            )
            if (onCalibrate != null && !playerLocked) ObsidianSecondaryButton(
                "Search & Destroy · lock player", onLockPlayer, Modifier.fillMaxWidth(), enabled = !state.calibrating
            )
        }
        state.importError?.let { Text(it, color = ObsidianColors.StatusWarning) }
    }
}

@Composable
private fun AutoStepConfigure(
    state: AutoStudioUiState,
    onPickMusic: () -> Unit,
    onClearMusic: () -> Unit,
    onPickGemma: () -> Unit,
    onSelectOutput: (ExportResolution, Int) -> Unit,
    onSelectAspectRatio: (AspectRatio) -> Unit,
    onSelectMode: (AutoMontageMode) -> Unit,
    onNext: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text("Music and output", style = MaterialTheme.typography.headlineSmall)
        Text("Music is optional. GHOST sets the length from gameplay.")
        TextButton(onClick = onPickGemma, enabled = !state.isImporting) {
            Text(if (state.gemmaInstalled) "Replace local GHOST E4B model" else "Import local GHOST E4B model")
        }
        if (state.gemmaInstalled) Text("Local model installed; native fallback if unavailable.",
            style = MaterialTheme.typography.bodySmall)
        state.importError?.let { Text(it, color = ObsidianColors.StatusWarning) }
        if (state.isImporting) CircularProgressIndicator(color = ObsidianColors.OrangeCore)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            item { AutoMontageModePicker(state.mode, onSelectMode) }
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
                        Text("Reels & Shorts", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Landscape" to AspectRatio.RATIO_16_9, "9:16" to AspectRatio.RATIO_9_16,
                                "1:1" to AspectRatio.RATIO_1_1).forEach { (label, ratio) ->
                                ObsidianFilterPill(label, state.exportSettings.aspectRatio == ratio,
                                    { onSelectAspectRatio(ratio) }, modifier = Modifier.weight(1f))
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                Triple("1080p30", ExportResolution.FHD_1080, 30),
                                Triple("1080p60", ExportResolution.FHD_1080, 60),
                                Triple("4K30", ExportResolution.UHD_4K, 30)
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
            text = when {
                !enabled -> "Check GHOST Engine"
                state.scanReview != null -> "Return to montage review"
                else -> "Create montage"
            },
            enabled = !state.isImporting,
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
internal fun AutoMontageModePicker(mode: AutoMontageMode, onSelect: (AutoMontageMode) -> Unit) {
    ObsidianCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Montage mode", style = MaterialTheme.typography.titleMedium)
            AutoMontageMode.entries.forEach { option ->
                ObsidianFilterPill(option.label, mode == option, { onSelect(option) }, Modifier.fillMaxWidth())
            }
            Text(
                if (mode == AutoMontageMode.SNIPER) "Uses verified shot impacts for sniper edits. Add music to sync those shots to beats."
                else "Builds a general highlight montage with GHOST creative editing.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun StagePulse(stage: String, measured: Float?, started: Long) {
    var elapsed by remember(started) { mutableStateOf(0L) }
    LaunchedEffect(started) {
        while (started > 0) {
            elapsed = SystemClock.elapsedRealtime() - started
            delay(1000)
        }
    }
    val glow by rememberInfiniteTransition(label = "Processing").animateFloat(
        .6f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "Orange pulse")
    val progress by animateFloatAsState(measured ?: 0f, tween(220), label = "Stage progress")
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val color = ObsidianColors.OrangeBright.copy(alpha = glow)
        if (measured == null) CircularProgressIndicator(color = color)
        else CircularProgressIndicator(progress = { progress }, color = color)
        Text(stage, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (measured != null) Text("${(100 * measured).toInt()}% of stage", color = color)
        if (started > 0) Text("Elapsed ${FormatUtils.formatDurationUs(elapsed * 1000)}")
    }
}

@Composable
private fun MontageReview(
    state: AutoStudioUiState, vm: AutoStudioViewModel, export: () -> Unit,
    pro: (String) -> Unit, projects: () -> Unit
) {
    val doc = state.preview
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.scanning) {
            StagePulse(state.scanMessage.orEmpty(), state.measured, state.startedMs)
            ObsidianSecondaryButton("Cancel", vm::stopForegroundWork, Modifier.fillMaxWidth())
            return@Column
        }
        state.statusNotice?.let { Text(it, color = ObsidianColors.StatusWarning) }
        val queue = state.scanReview
        if (queue != null && state.reviewingScan) {
            PendingScanReview(queue, state.reviewEventId, vm)
            if (doc != null) ObsidianSecondaryButton("Back to montage", { vm.showScanReview(false) }, Modifier.fillMaxWidth())
            return@Column
        }
        if (doc == null) {
            if (queue != null && !state.hasSavedMontage) {
                ScanReviewActions(queue, vm::buildReviewedMontage)
                ObsidianSecondaryButton("Review uncertain events", { vm.showScanReview(true) }, Modifier.fillMaxWidth())
            } else {
                Text("Montage preview is unavailable", style = MaterialTheme.typography.titleMedium)
                if (state.selectedVideos.isNotEmpty() && !state.hasSavedMontage)
                    ObsidianPrimaryButton("Retry analysis", vm::analyze, Modifier.fillMaxWidth())
            }
            if (!state.hasSavedMontage) {
                if (vm.canCalibrateReplay && (queue == null || !queue.canBuild))
                    ObsidianSecondaryButton("Recalibrate gameplay", vm::recalibrateAndRescan, Modifier.fillMaxWidth())
                ObsidianSecondaryButton("Back to music and output", vm::changeInputs, Modifier.fillMaxWidth())
            }
            if (queue == null || state.hasSavedMontage) {
                state.savedProjectId?.takeIf { state.hasSavedMontage }?.let { id ->
                    ObsidianSecondaryButton("Retry saved preview", { vm.usePlan {} }, Modifier.fillMaxWidth())
                    ObsidianSecondaryButton("Open project in Pro Studio", { pro(id) }, Modifier.fillMaxWidth())
                }
                ObsidianSecondaryButton("Projects", projects, Modifier.fillMaxWidth())
            }
            return@Column
        }
        val plan = requireNotNull(doc.montagePlan)
        val flagged = remember(plan) { plan.candidates.filter { it.reviewRequired && plan.scanReview == null } }
        var reviewIndex by remember(doc) { mutableStateOf(-1) }
        val candidate = flagged.getOrNull(reviewIndex)
        val playback = remember(doc, candidate) {
            candidate?.let { com.vyomyn.ai.ghost.edit.ReviewSegment.source(doc,it) } ?: doc
        }
        fun selectReview(index: Int) { reviewIndex = index }
        BackHandler(enabled = candidate != null) { selectReview(-1) }
        key(playback) { AutoPlayback(doc, playback, candidate != null, vm) }
        if (candidate != null) {
            val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences(
                "ghost_candidate_reviews",android.content.Context.MODE_PRIVATE)
            val key = com.vyomyn.ai.ghost.edit.ReviewSegment.key(plan,candidate)
            var confirmed by remember(key) { mutableStateOf(prefs.getBoolean(key,false)) }
            Text("Source · %.3f s".format(candidate.firstChangedTick/6_000_000.0))
            Text("Counter ${candidate.before} → ${candidate.after} · ${candidate.supportFrames} supporting frames")
            Text(when (candidate.status) {
                "adaptive_recovery_review" -> "Recovered by dense sampling. The displayed change needs verification."
                "gap_review" -> "A gap separates the counter observations."
                "multi_kill_review" -> "The counter increased by multiple steps."
                "counter_reversal" -> "The counter decreased."
                else -> "Unverified change"
            })
            Text(if (confirmed) "Confirmed by you · Scanner flag retained" else "Unresolved · Retained by default")
            TextButton(onClick = {
                confirmed = !confirmed
                prefs.edit().putBoolean(key,confirmed).apply()
            }) { Text(if (confirmed) "Mark uncertain" else "Confirm candidate") }
            if (flagged.size > 1) TextButton(onClick = { selectReview((reviewIndex+1)%flagged.size) }) {
                Text("Next flagged candidate")
            }
            TextButton(onClick = { selectReview(-1) }) { Text("Back to montage") }
            return@Column
        }
        Text(doc.autoConfig.mode.label, style = MaterialTheme.typography.titleMedium)
        if (doc.autoConfig.mode == AutoMontageMode.SNIPER) {
            val syncCount = doc.sniperSync?.alignments?.count { it.cueTick != null } ?: 0
            val impacts = doc.sniperVisualImpacts.size
            val rhythm = when {
                syncCount > 0 -> "$syncCount shot-to-beat alignments from $impacts verified impacts"
                impacts == 0 -> "No shots met the audio, frame and counter evidence requirements."
                doc.autoConfig.musicAssetId == null -> "$impacts verified impacts · add music to align shots to beats"
                else -> "$impacts verified impacts · no safe beat alignment was applied"
            }
            Text(rhythm, style = MaterialTheme.typography.bodySmall)
        }
        Text(if (doc.gemmaSelection != null) "Gemma-selected effects" else "Native creative editing",
            style = MaterialTheme.typography.bodySmall)
        Text("${doc.videoClips.size} clips · ${plan.candidates.size} candidates",style = MaterialTheme.typography.titleMedium)
        val uncertainCount = (queue?.reviewable?.size ?: 0) + (queue?.conflicts?.size ?: 0)
        if (uncertainCount > 0) TextButton(onClick = { vm.showScanReview(true) }) {
            Text("Review $uncertainCount uncertain events")
        } else if (flagged.isNotEmpty()) TextButton(onClick = { selectReview(0) }) {
            Text("Review ${flagged.size} flagged events")
        }
        Text(if (plan.scanReview == null) "All candidate brackets retained" else
            "Supported and user-confirmed anchors retained", color = ObsidianColors.TextSecondary)
        ObsidianPrimaryButton("Export Montage", export, Modifier.fillMaxWidth())
        ObsidianSecondaryButton("Edit in Pro Studio", { vm.usePlan { pro(it.id) } }, Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun AutoPlayback(doc: ProjectDocument, playback: ProjectDocument, audition: Boolean, vm: AutoStudioViewModel) {
        val controller = vm.previewController
        val events by controller.events.collectAsStateWithLifecycle()
        val global by vm.globalActiveExport.collectAsStateWithLifecycle()
        val state by vm.uiState.collectAsStateWithLifecycle()
        var visible by remember { mutableStateOf(false) }
        var full by remember { mutableStateOf(false) }
        var attachedPlayer by remember { mutableStateOf<androidx.media3.common.Player?>(null) }
        var position by remember(doc) { mutableStateOf(0L) }
        var scrub by remember { mutableStateOf<Float?>(null) }
        LifecycleStartEffect(playback) {
            vm.reviewSegment(playback.takeIf { audition })
            visible = true
            onStopOrDispose { visible = false; attachedPlayer = null; vm.releasePreview() }
        }
        LaunchedEffect(visible, global?.jobId, playback, state.previewAttempt, events.errorMessage) {
            if (!visible || global != null) {
                attachedPlayer = null
                return@LaunchedEffect
            }
            if (events.errorMessage != null) return@LaunchedEffect
            while (true) {
                val attached = vm.preparePreview(doc)
                attachedPlayer = if (attached) controller.player else null
                if (state.statusNotice?.startsWith("Preview could not start") == true) break
                if (attached) {
                    position = controller.currentTimelinePositionUs(playback)
                }
                delay(if (attached) 120 else 600)
            }
        }
        val player: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().background(Color.Black)) {
                if (visible && global == null && attachedPlayer != null) {
                    AndroidView(factory = { PlayerView(it).apply { useController = false } },
                        update = { it.player = attachedPlayer },
                        onRelease = { it.player = null },
                        modifier = if (full) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                } else Text("Waiting for playback resources", Modifier.padding(12.dp))
                Slider(enabled = attachedPlayer != null && events.errorMessage == null, value = scrub ?: (position.toFloat() / playback.totalDurationUs).coerceIn(0f, 1f),
                    onValueChange = { scrub = it }, onValueChangeFinished = {
                        scrub?.let { controller.seekToTimelineUs((it * playback.totalDurationUs).toLong(), playback) }
                        scrub = null
                    }, colors = SliderDefaults.colors(thumbColor = ObsidianColors.OrangeCore,
                        activeTrackColor = ObsidianColors.OrangeCore))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { controller.togglePlayPause() }, enabled = attachedPlayer != null && events.errorMessage == null) {
                        Text(if (events.isPlaying) "Pause" else "Play")
                    }
                    Text("${FormatUtils.formatDurationUs(position)} / ${FormatUtils.formatDurationUs(playback.totalDurationUs)}",
                        style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { full = !full }) { Text(if (full) "Exit" else "Full screen") }
                }
            }
        }
        BackHandler(enabled = full) { full = false }
        if (full) Dialog(onDismissRequest = { full = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black)) { player() }
        } else player()
        events.errorMessage?.let { Text(it, color = ObsidianColors.StatusWarning) }
        if (events.errorMessage != null || state.statusNotice?.startsWith("Preview could not start") == true)
            TextButton(onClick = vm::retryPlayback) { Text("Retry playback") }
}

@Composable
internal fun ScanReviewActions(queue: AutoScanReview, onCreate: () -> Unit) {
    Text("${queue.readyCount} supported highlights · ${queue.confirmed.size} confirmed by you")
    if (queue.reviewable.isNotEmpty() || queue.conflicts.isNotEmpty()) {
        Text("Only supported highlights and the events you confirm will be used as montage anchors.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (!queue.canBuild) {
        Text(if (queue.reviewable.isEmpty())
            "No supported highlights. Check the counter and, for SnD, the player name in calibration."
        else "Review and confirm at least one event to create a montage.", color = ObsidianColors.StatusWarning)
    } else {
        ObsidianPrimaryButton("Build montage", onCreate, Modifier.fillMaxWidth(), testTag = "auto_build_reviewed")
    }
}

@Composable
private fun PendingScanReview(queue: AutoScanReview, eventId: String?, vm: AutoStudioViewModel) {
    val events = remember(queue.reviewable, queue.conflicts) {
        (queue.reviewable + queue.conflicts).sortedBy { it.firstChangedTick }
    }
    val index = events.indexOfFirst { it.id == eventId }.coerceAtLeast(0)
    val event = events.getOrNull(index)
    BackHandler { vm.showScanReview(false) }
    Text(if (events.isEmpty()) "Gameplay scan complete" else "Review scanner events",
        style = MaterialTheme.typography.titleMedium)
    if (queue.dismissedReadChanges > 0)
        Text("${queue.dismissedReadChanges} brief counter changes returned to their original value and were excluded.")
    if (event != null) {
        val segment = remember(event) { vm.candidateSource(event) }
        Text("Event ${index + 1} of ${events.size} · Source ${FormatUtils.formatDurationUs(event.firstChangedTick / 6)}")
        Text("Counter ${event.before} → ${event.after} · ${event.supportFrames} supporting reads")
        Text(reviewReason(event))
        if (segment != null) key(segment) { AutoPlayback(segment, segment, true, vm) }
        if (event in queue.reviewable) {
            val confirmed = event.id in queue.confirmed
            Text(if (confirmed) "Confirmed by you" else "Uncertain · excluded as an anchor",
                style = MaterialTheme.typography.bodySmall)
            ObsidianSecondaryButton(if (confirmed) "Undo confirmation" else "Confirm visible highlight",
                { vm.toggleCandidate(event.id) }, Modifier.fillMaxWidth())
        } else Text("Scanner conflict · excluded as an anchor", color = ObsidianColors.StatusWarning)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { vm.selectScanEvent(events[index - 1].id) }, enabled = index > 0) { Text("Previous") }
            TextButton(onClick = { vm.showScanReview(false) }) { Text("Done") }
            TextButton(onClick = { vm.selectScanEvent(events[index + 1].id) }, enabled = index < events.lastIndex) { Text("Next") }
        }
    }
    ScanReviewActions(queue, vm::buildReviewedMontage)
}

private fun reviewReason(candidate: CounterChange): String = when (candidate.status) {
    "unverified_transition" -> "Nearby frames did not independently confirm this counter change."
    "adaptive_recovery_review" -> "Recovered by dense sampling. Check the footage around the change."
    "gap_review" -> "A gap separates the counter observations."
    "multi_kill_review" -> "The counter increased by multiple steps."
    "counter_reversal" -> "The counter decreased."
    "counter_conflict_review" -> "The supporting interval overlaps a conflicting read."
    else -> "Dense reads disagree with the expected one-step counter change."
}

@Composable
private fun AutoStepExport(
    state: AutoStudioUiState,
    exportState: ActiveExportUiState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onReturnPreview: () -> Unit,
    onOpenProjects: () -> Unit,
    onOpenInPro: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var savedGalleryMsg by remember { mutableStateOf<String?>(null) }
    var shareErrorMsg by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (exportState.state == "IDLE") {
            StagePulse("Preparing export", null, state.startedMs)
        } else if (exportState.isRunning) {
            StagePulse(exportState.statusMessage, exportState.measuredStage, state.startedMs)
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
            var previewPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
            LifecycleStartEffect(exportState.outputPath) {
                if (completedFile.exists()) previewPlayer = ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(completedFile)))
                    prepare()
                }
                onStopOrDispose { previewPlayer?.release(); previewPlayer = null }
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
                    ExportSpecRow("Requested cadence", "${state.exportSettings.frameRate} fps")
                    ExportSpecRow("Verified Size", FormatUtils.formatFileSize(exportState.outputSizeBytes))
                    exportState.warnings.forEach { message ->
                        Text(message,style = MaterialTheme.typography.bodySmall)
                    }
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

            Column(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ObsidianSecondaryButton(
                    text = "Share",
                    onClick = {
                        val res = FormatUtils.shareExportedVideo(context, exportState.outputPath, "VYOMYN Montage")
                        shareErrorMsg = if (res.isFailure) res.exceptionOrNull()?.message else null
                    },
                    modifier = Modifier.fillMaxWidth(),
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
                            savedGalleryMsg = if (res.isSuccess) "Saved to Movies/VYOMYN Studio" else "Save failed: ${res.exceptionOrNull()?.message}"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    leadingContent = { Icon(Icons.Outlined.Download, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(18.dp)) }
                )
                ObsidianSecondaryButton(
                    text = "Projects",
                    onClick = onOpenProjects,
                    modifier = Modifier.fillMaxWidth(),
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
            ObsidianSecondaryButton("Back to preview", onReturnPreview, Modifier.fillMaxWidth())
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
