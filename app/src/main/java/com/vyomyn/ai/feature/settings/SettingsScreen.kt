package com.vyomyn.ai.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vyomyn.ai.BuildConfig
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.ObsidianBottomNavBar
import com.vyomyn.ai.core.designsystem.ObsidianBrandHeader
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianFilterPill
import com.vyomyn.ai.core.designsystem.ObsidianNavTab
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.core.designsystem.ObsidianSwitch
import com.vyomyn.ai.data.preferences.UserPreferences
import com.vyomyn.ai.data.storage.StorageUsageSnapshot
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.BitratePreset
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SettingsDialogSection {
    NONE,
    EDIT_PREFS,
    EXPORT_SETTINGS,
    STORAGE,
    NOTIFICATIONS,
    APPEARANCE,
    ABOUT
}

/**
 * Settings Screen matching 04_settings_ghost.png Panel 1:
 * - Zero main-thread disk inspection or asset I/O (P5)
 * - Strictly NO performance mode selector, NO quality-performance toggle,
 *   NO unapproved theme customization, and NO third-party AI settings.
 */
@Composable
fun SettingsScreen(
    container: AppContainer,
    onOpenGhostEngine: () -> Unit,
    onSelectNavTab: (ObsidianNavTab) -> Unit
) {
    val prefs by container.preferencesRepository.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences())
    val policy by container.resourcePolicyManager.policy.collectAsStateWithLifecycle()
    val caps by container.deviceCapabilitiesFlow.collectAsStateWithLifecycle()
    val ghostAvailability by container.ghostGateway.availabilityProvider.availability.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var activeDialog by remember { mutableStateOf(SettingsDialogSection.NONE) }
    var storageSnapshot by remember { mutableStateOf<StorageUsageSnapshot?>(null) }
    var clearedMessage by remember { mutableStateOf<String?>(null) }
    var notifPermissionNotice by remember { mutableStateOf<String?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifPermissionNotice = if (granted) {
            "Notification permission granted."
        } else {
            "Notification permission denied by Android. Export alerts will not appear in the status bar."
        }
    }

    LaunchedEffect(Unit) {
        storageSnapshot = withContext(Dispatchers.IO) {
            container.storageManager.inspectStorageUsage()
        }
    }

    val ensureNotificationPermissionIfNeeded: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    ObsidianScreenBackground {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                ObsidianBottomNavBar(
                    selectedTab = ObsidianNavTab.SETTINGS,
                    onSelectTab = onSelectNavTab
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = ObsidianDimensions.MaxContentWidth)
                        .statusBarsPadding()
                        .testTag("settings_screen_list"),
                    contentPadding = PaddingValues(
                        start = ObsidianDimensions.ScreenHorizontalPadding,
                        end = ObsidianDimensions.ScreenHorizontalPadding,
                        top = 12.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        ObsidianBrandHeader(compact = true)
                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    item {
                        SettingsRowCard(
                            icon = Icons.Outlined.Memory,
                            title = "GHOST Engine",
                            subtitle = when (ghostAvailability) {
                                is GhostAvailabilityState.Available -> "Engine verified on-device"
                                is GhostAvailabilityState.Incompatible -> "Incompatible local artifacts"
                                is GhostAvailabilityState.Unavailable -> "Inspect engine availability & models"
                                GhostAvailabilityState.Checking -> "Inspecting local storage..."
                            },
                            warmHighlight = true,
                            testTag = "settings_ghost_engine_row",
                            onClick = onOpenGhostEngine
                        )
                    }

                    item {
                        SettingsRowCard(
                            icon = Icons.Outlined.Tune,
                            title = "Edit Preferences",
                            subtitle = "Default aspect ratio (${prefs.defaultAspectRatio.label}), snapping & haptics",
                            testTag = "settings_edit_prefs_row",
                            onClick = { activeDialog = SettingsDialogSection.EDIT_PREFS }
                        )
                    }

                    item {
                        SettingsRowCard(
                            icon = Icons.Outlined.Movie,
                            title = "Export Settings",
                            subtitle = "${prefs.defaultExportResolution.label} • ${prefs.defaultExportFps}fps • ${prefs.defaultExportCodec.label}",
                            testTag = "settings_export_row",
                            onClick = { activeDialog = SettingsDialogSection.EXPORT_SETTINGS }
                        )
                    }

                    item {
                        val snap = storageSnapshot
                        SettingsRowCard(
                            icon = Icons.Outlined.Folder,
                            title = "Storage",
                            subtitle = if (snap != null) {
                                "App data: ${FormatUtils.formatFileSize(snap.totalAppUsedBytes)} • Free: ${FormatUtils.formatFileSize(snap.availableDeviceBytes)}"
                            } else {
                                "Calculating local storage usage..."
                            },
                            testTag = "settings_storage_row",
                            onClick = {
                                clearedMessage = null
                                activeDialog = SettingsDialogSection.STORAGE
                                scope.launch {
                                    storageSnapshot = withContext(Dispatchers.IO) {
                                        container.storageManager.inspectStorageUsage()
                                    }
                                }
                            }
                        )
                    }

                    item {
                        SettingsRowCard(
                            icon = Icons.Outlined.Notifications,
                            title = "Notifications",
                            subtitle = "Processing and export alerts",
                            testTag = "settings_notifications_row",
                            onClick = {
                                notifPermissionNotice = null
                                activeDialog = SettingsDialogSection.NOTIFICATIONS
                            }
                        )
                    }

                    item {
                        SettingsRowCard(
                            icon = Icons.Outlined.Brush,
                            title = "Appearance",
                            subtitle = "Obsidian 3D visual system (locked)",
                            testTag = "settings_appearance_row",
                            onClick = { activeDialog = SettingsDialogSection.APPEARANCE }
                        )
                    }

                    item {
                        SettingsRowCard(
                            icon = Icons.Outlined.Info,
                            title = "About",
                            subtitle = "Version ${BuildConfig.VERSION_NAME}, Space Grotesk license & diagnostics",
                            testTag = "settings_about_row",
                            onClick = { activeDialog = SettingsDialogSection.ABOUT }
                        )
                    }
                }
            }
        }
    }

    when (activeDialog) {
        SettingsDialogSection.EDIT_PREFS -> {
            AlertDialog(
                onDismissRequest = { activeDialog = SettingsDialogSection.NONE },
                containerColor = ObsidianColors.SurfaceCardMid,
                title = { Text("Edit Preferences", color = ObsidianColors.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Default Aspect Ratio", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(AspectRatio.RATIO_16_9, AspectRatio.RATIO_9_16, AspectRatio.RATIO_1_1).forEach { ar ->
                                ObsidianFilterPill(
                                    text = ar.label,
                                    selected = prefs.defaultAspectRatio == ar,
                                    onClick = { scope.launch { container.preferencesRepository.updateDefaultAspectRatio(ar) } },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        SettingSwitchLine("Timeline Magnetic Snapping", prefs.snapToTimelineEnabled) {
                            scope.launch { container.preferencesRepository.setSnapToTimeline(it) }
                        }
                        SettingSwitchLine("Gentle Platform Haptics", prefs.hapticsEnabled) {
                            scope.launch { container.preferencesRepository.setHapticsEnabled(it) }
                        }
                        SettingSwitchLine("Automatic Project Autosave", prefs.autosaveEnabled) {
                            scope.launch { container.preferencesRepository.setAutosaveEnabled(it) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialog = SettingsDialogSection.NONE }) {
                        Text("Done", color = ObsidianColors.OrangeCore)
                    }
                }
            )
        }

        SettingsDialogSection.EXPORT_SETTINGS -> {
            AlertDialog(
                onDismissRequest = { activeDialog = SettingsDialogSection.NONE },
                containerColor = ObsidianColors.SurfaceCardMid,
                title = { Text("Default Export Settings", color = ObsidianColors.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Default Resolution", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ExportResolution.entries.forEach { res ->
                                ObsidianFilterPill(
                                    text = res.label,
                                    selected = prefs.defaultExportResolution == res,
                                    onClick = { scope.launch { container.preferencesRepository.updateExportDefaults(resolution = res) } },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Text("Default Frame Rate", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(24, 30, 60).forEach { fps ->
                                ObsidianFilterPill(
                                    text = "${fps}fps",
                                    selected = prefs.defaultExportFps == fps,
                                    onClick = { scope.launch { container.preferencesRepository.updateExportDefaults(fps = fps) } },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Text("Default Bitrate", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BitratePreset.entries.forEach { b ->
                                ObsidianFilterPill(
                                    text = b.label,
                                    selected = prefs.defaultExportBitrate == b,
                                    onClick = { scope.launch { container.preferencesRepository.updateExportDefaults(bitrate = b) } },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        Text("Default Codec", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ExportCodec.entries.forEach { c ->
                                ObsidianFilterPill(
                                    text = c.label,
                                    selected = prefs.defaultExportCodec == c,
                                    onClick = { scope.launch { container.preferencesRepository.updateExportDefaults(codec = c) } },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialog = SettingsDialogSection.NONE }) {
                        Text("Done", color = ObsidianColors.OrangeCore)
                    }
                }
            )
        }

        SettingsDialogSection.STORAGE -> {
            val snap = storageSnapshot
            AlertDialog(
                onDismissRequest = { activeDialog = SettingsDialogSection.NONE },
                containerColor = ObsidianColors.SurfaceCardMid,
                title = { Text("Local Storage & Caches", color = ObsidianColors.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (snap == null) {
                            Text("Inspecting local app storage...", style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text("Available Device Space: ${FormatUtils.formatFileSize(snap.availableDeviceBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Project Documents & Snapshots: ${FormatUtils.formatFileSize(snap.projectDocsBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Managed Local Copies: ${FormatUtils.formatFileSize(snap.managedMediaBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Thumbnail & Waveform Cache: ${FormatUtils.formatFileSize(snap.thumbnailCacheBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Proxy & Temp Cache: ${FormatUtils.formatFileSize(snap.proxyCacheBytes + snap.tempExportBytes)}", style = MaterialTheme.typography.bodySmall)
                            Text("Exported Videos: ${FormatUtils.formatFileSize(snap.exportedVideosBytes)}", style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        ObsidianSecondaryButton(
                            text = "Clear Regenerable Caches",
                            onClick = {
                                scope.launch {
                                    val freed = withContext(Dispatchers.IO) {
                                        val bytes = container.storageManager.clearRegenerableCaches()
                                        container.mediaImportManager.clearMemoryCaches()
                                        storageSnapshot = container.storageManager.inspectStorageUsage()
                                        bytes
                                    }
                                    clearedMessage = "Cleared ${FormatUtils.formatFileSize(freed)} of regenerable cache. Active exports, projects, and media untouched."
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        clearedMessage?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusSuccess)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialog = SettingsDialogSection.NONE }) {
                        Text("Close", color = ObsidianColors.OrangeCore)
                    }
                }
            )
        }

        SettingsDialogSection.NOTIFICATIONS -> {
            AlertDialog(
                onDismissRequest = { activeDialog = SettingsDialogSection.NONE },
                containerColor = ObsidianColors.SurfaceCardMid,
                title = { Text("Notifications", color = ObsidianColors.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingSwitchLine("Active Export Progress Alerts", prefs.exportProgressNotifications) { enabled ->
                            if (enabled) ensureNotificationPermissionIfNeeded()
                            scope.launch { container.preferencesRepository.updateNotifications(progress = enabled) }
                        }
                        SettingSwitchLine("Export Complete Notifications", prefs.exportCompleteNotifications) { enabled ->
                            if (enabled) ensureNotificationPermissionIfNeeded()
                            scope.launch { container.preferencesRepository.updateNotifications(complete = enabled) }
                        }
                        notifPermissionNotice?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusWarning)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialog = SettingsDialogSection.NONE }) {
                        Text("Done", color = ObsidianColors.OrangeCore)
                    }
                }
            )
        }

        SettingsDialogSection.APPEARANCE -> {
            AlertDialog(
                onDismissRequest = { activeDialog = SettingsDialogSection.NONE },
                containerColor = ObsidianColors.SurfaceCardMid,
                title = { Text("Obsidian 3D Appearance", color = ObsidianColors.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Theme: Obsidian 3D Matte Charcoal (Locked)", style = MaterialTheme.typography.titleSmall)
                        Text("Accent: Restrained Obsidian Orange (#FF7A1A)", style = MaterialTheme.typography.bodySmall)
                        Text("Typography: Locally bundled Space Grotesk (Offline)", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "VYOMYN Studio preserves its locked Obsidian 3D visual identity across all studio screens while honoring Android system font scaling and reduced-motion accessibility preferences.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialog = SettingsDialogSection.NONE }) {
                        Text("Close", color = ObsidianColors.OrangeCore)
                    }
                }
            )
        }

        SettingsDialogSection.ABOUT -> {
            val fontLicenseText by produceState(initialValue = "Loading typography license...", key1 = context) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        context.assets.open("licenses/SPACE_GROTESK_LICENSE_NOTICE.txt").bufferedReader().use { it.readText() }
                    }.getOrDefault("Space Grotesk — SIL Open Font License 1.1")
                }
            }
            AlertDialog(
                onDismissRequest = { activeDialog = SettingsDialogSection.NONE },
                containerColor = ObsidianColors.SurfaceCardMid,
                title = { Text("About VYOMYN Studio", color = ObsidianColors.TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Version: ${BuildConfig.VERSION_NAME} (Offline-First Native Android)", style = MaterialTheme.typography.titleSmall)
                        Text("Network Permission: None (Zero cloud uploads / Zero third-party AI)", style = MaterialTheme.typography.bodySmall, color = ObsidianColors.StatusSuccess)
                        Text(
                            "Display Modes: Up to ${policy.maxSupportedRefreshRateHz.toInt()} Hz (ARR: ${if (policy.hasArrSupport) "Supported" else "Window Hint"}) • Automatic optimization active",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            "Hardware Encoders: H.264 (${if (caps.h264.hasHardwareEncoder) "HW" else "SW/None"}), HEVC (${if (caps.hevc.hasHardwareEncoder) "HW" else "N/A"}) • Thermal: ${policy.thermalTier.label}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(fontLicenseText, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.TextMuted)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialog = SettingsDialogSection.NONE }) {
                        Text("Close", color = ObsidianColors.OrangeCore)
                    }
                }
            )
        }

        SettingsDialogSection.NONE -> Unit
    }
}

@Composable
private fun SettingsRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    warmHighlight: Boolean = false,
    testTag: String,
    onClick: () -> Unit
) {
    ObsidianCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        warmHighlight = warmHighlight,
        accentGlow = warmHighlight,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (warmHighlight) ObsidianColors.OrangeBright else ObsidianColors.IconPrimary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = if (warmHighlight) ObsidianColors.OrangeCore else ObsidianColors.IconMuted
            )
        }
    }
}

@Composable
private fun SettingSwitchLine(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = ObsidianColors.TextPrimary, modifier = Modifier.weight(1f))
        ObsidianSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
