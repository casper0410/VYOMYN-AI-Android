package com.vyomyn.ai.feature.ghostmanagement

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.GhostHoodEmblem
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianFilterPill
import com.vyomyn.ai.core.designsystem.ObsidianPrimaryButton
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.core.designsystem.ObsidianTopBar
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import com.vyomyn.ai.ghost.api.GhostCapability
import com.vyomyn.ai.ghost.api.GhostModuleCategory
import kotlinx.coroutines.launch

/**
 * GHOST Engine Screen matching 04_settings_ghost.png Panel 2.
 * Strictly truthful: reports actual inspected local availability without fabricated version numbers,
 * fabricated model sizes, or fake update/training controls.
 */
@Composable
fun GhostEngineScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenModelManagement: () -> Unit
) {
    val availability by container.ghostGateway.availabilityProvider.availability.collectAsStateWithLifecycle()
    val assets by container.ghostGateway.assetManager.inspectedAssets.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var scanNotice by remember { mutableStateOf<String?>(null) }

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
            ObsidianTopBar(title = "GHOST Engine", onBack = onBack)

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .testTag("ghost_engine_screen"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 20.dp)
            ) {
                item {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        GhostHoodEmblem(size = 124.dp, withLayeredPlate = true)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row {
                            Text("GH", style = MaterialTheme.typography.displaySmall.copy(letterSpacing = 5.sp, color = ObsidianColors.MetallicWhite))
                            Text("O", style = MaterialTheme.typography.displaySmall.copy(letterSpacing = 5.sp, color = ObsidianColors.OrangeCore))
                            Text("ST", style = MaterialTheme.typography.displaySmall.copy(letterSpacing = 5.sp, color = ObsidianColors.MetallicWhite))
                        }
                        Text(
                            text = "VYOMYN INTELLIGENCE ENGINE",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 2.4.sp, color = ObsidianColors.TextSecondary)
                        )
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GhostPillarTile(Icons.Outlined.Bolt, "On-Device", "Private", Modifier.weight(1f))
                        GhostPillarTile(Icons.Outlined.Shield, "Offline", "Zero Cloud", Modifier.weight(1f))
                        GhostPillarTile(Icons.Outlined.Layers, "Boundary", "Isolated", Modifier.weight(1f))
                        GhostPillarTile(
                            Icons.Outlined.GpsFixed,
                            "Runtime",
                            if (availability is GhostAvailabilityState.Available) "Active" else "Pending",
                            Modifier.weight(1f)
                        )
                    }
                }

                item {
                    ObsidianCard(
                        modifier = Modifier.fillMaxWidth().testTag("ghost_installed_models_card"),
                        accentGlow = true
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Verified Installed Models (${assets.size})",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                val isReady = availability is GhostAvailabilityState.Available
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isReady) Color(0x282CC567) else Color(0x28F5A623))
                                        .border(
                                            1.dp,
                                            (if (isReady) ObsidianColors.StatusSuccess else ObsidianColors.StatusWarning).copy(alpha = 0.6f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = when (availability) {
                                            is GhostAvailabilityState.Available -> "Ready"
                                            is GhostAvailabilityState.Incompatible -> "Incompatible"
                                            is GhostAvailabilityState.Unavailable -> "Not Installed"
                                            GhostAvailabilityState.Checking -> "Scanning"
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                                        color = if (isReady) ObsidianColors.StatusSuccess else ObsidianColors.StatusWarning
                                    )
                                }
                            }

                            Text(
                                text = when (val a = availability) {
                                    is GhostAvailabilityState.Unavailable -> a.reason
                                    is GhostAvailabilityState.Incompatible -> a.reason
                                    is GhostAvailabilityState.Available -> "GHOST runtime ${a.runtimeVersion} verified with ${a.verifiedCapabilities.size} capabilities."
                                    GhostAvailabilityState.Checking -> "Inspecting local app-private GHOST directory..."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = ObsidianColors.TextSecondary
                            )

                            Text(
                                text = "Local Runtime Storage: ${container.ghostGateway.assetManager.getGhostStoragePath()}",
                                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                                color = ObsidianColors.TextMuted
                            )
                        }
                    }
                }

                item {
                    ObsidianSecondaryButton(
                        text = "Inspect Planned Modules & Capabilities",
                        onClick = onOpenModelManagement,
                        testTag = "ghost_open_model_management",
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                scanNotice?.let { msg ->
                    item {
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.OrangeBright)
                    }
                }
            }

            ObsidianPrimaryButton(
                text = "Refresh Local Engine Scan",
                onClick = {
                    scope.launch {
                        val refreshed = container.ghostGateway.availabilityProvider.refreshAvailability()
                        scanNotice = when (refreshed) {
                            is GhostAvailabilityState.Unavailable -> "Local scan complete: 0 verified GHOST runtime artifacts found."
                            is GhostAvailabilityState.Incompatible -> refreshed.reason
                            is GhostAvailabilityState.Available -> "Verified GHOST runtime ${refreshed.runtimeVersion}."
                            GhostAvailabilityState.Checking -> "Scanning..."
                        }
                    }
                },
                testTag = "ghost_rescan_button",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                leadingContent = {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, tint = ObsidianColors.TextPrimary, modifier = Modifier.size(18.dp))
                }
            )
        }
    }
}

/**
 * GHOST Model Management Screen matching 04_settings_ghost.png Panel 3 with truthful module slots.
 */
@Composable
fun GhostModelManagementScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenModuleDetails: (GhostModuleCategory) -> Unit
) {
    val verifiedCaps by container.ghostGateway.capabilityProvider.verifiedCapabilities.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<GhostModuleCategory?>(null) }

    val modules = listOf(
        Triple(GhostModuleCategory.VISION, "Gameplay Vision", "Planned module for kill, assist, objective, and round event detection."),
        Triple(GhostModuleCategory.EDIT, "Edit & Montage", "Planned module for smart cuts, pacing, and beat synchronization."),
        Triple(GhostModuleCategory.ENHANCE, "Enhancement", "Planned module for editing suggestions and visual clarity assistance.")
    ).filter { filter == null || it.first == filter }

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
            ObsidianTopBar(title = "Model Management", onBack = onBack)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ObsidianFilterPill("All", filter == null, { filter = null }, modifier = Modifier.weight(1f))
                GhostModuleCategory.entries.forEach { cat ->
                    ObsidianFilterPill(cat.label, filter == cat, { filter = cat }, modifier = Modifier.weight(1f))
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(modules) { (cat, name, desc) ->
                    val hasVerified = verifiedCaps.any { it.category == cat }
                    val icon = when (cat) {
                        GhostModuleCategory.VISION -> Icons.Outlined.GpsFixed
                        GhostModuleCategory.EDIT -> Icons.Outlined.Movie
                        GhostModuleCategory.ENHANCE -> Icons.Outlined.AutoAwesome
                    }
                    ObsidianCard(
                        modifier = Modifier.fillMaxWidth(),
                        accentGlow = hasVerified,
                        onClick = { onOpenModuleDetails(cat) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1F1915))
                                    .border(1.dp, ObsidianColors.OrangeBorderSoft, RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(icon, contentDescription = null, tint = ObsidianColors.OrangeCore)
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(name, style = MaterialTheme.typography.titleMedium)
                                Text(desc, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    text = if (hasVerified) "Verified Active" else "Not Installed • Runtime Pending",
                                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                                    color = if (hasVerified) ObsidianColors.StatusSuccess else ObsidianColors.StatusWarning
                                )
                            }
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = ObsidianColors.IconMuted)
                        }
                    }
                }

                item {
                    ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Outlined.Info, contentDescription = null, tint = ObsidianColors.IconMuted)
                            Text(
                                text = "Model distribution, updates, and on-device training are intentionally omitted until the official GHOST runtime contract and verification specification are delivered.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * GHOST Model Details Screen matching 04_settings_ghost.png Panel 4.
 * Driven strictly from live GhostEngineGateway availability & inspectedAssets (G2) — zero hardcoded status/version strings.
 */
@Composable
fun GhostModelDetailsScreen(
    category: GhostModuleCategory,
    container: AppContainer,
    onBack: () -> Unit
) {
    val availability by container.ghostGateway.availabilityProvider.availability.collectAsStateWithLifecycle()
    val inspectedAssets by container.ghostGateway.assetManager.inspectedAssets.collectAsStateWithLifecycle()
    val verifiedCaps by container.ghostGateway.capabilityProvider.verifiedCapabilities.collectAsStateWithLifecycle()

    val capsForModule = GhostCapability.entries.filter { it.category == category }
    val matchingAssets = inspectedAssets.filter { it.category == category }
    val moduleVerified = capsForModule.any { it in verifiedCaps } && availability is GhostAvailabilityState.Available
    val totalModuleBytes = matchingAssets.sumOf { it.sizeBytes }
    val runtimeVersion = (availability as? GhostAvailabilityState.Available)?.runtimeVersion ?: "None"

    val title = when (category) {
        GhostModuleCategory.VISION -> "Gameplay Vision"
        GhostModuleCategory.EDIT -> "Edit & Montage"
        GhostModuleCategory.ENHANCE -> "Enhancement"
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
            ObsidianTopBar(title = "Model Details", onBack = onBack)

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item {
                    ObsidianCard(modifier = Modifier.fillMaxWidth(), accentGlow = true) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(title, style = MaterialTheme.typography.titleLarge)
                            val statusText = when (val a = availability) {
                                is GhostAvailabilityState.Available -> if (moduleVerified) {
                                    "Status: Verified Active (${a.runtimeVersion})"
                                } else {
                                    "Status: Runtime installed, module not active"
                                }
                                is GhostAvailabilityState.Incompatible -> "Status: Incompatible (${a.reason})"
                                is GhostAvailabilityState.Unavailable -> "Status: Not Installed (${a.reason})"
                                GhostAvailabilityState.Checking -> "Status: Inspecting local GHOST storage..."
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (moduleVerified) ObsidianColors.StatusSuccess else ObsidianColors.StatusWarning
                            )
                        }
                    }
                }

                item {
                    Text("Capabilities", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            capsForModule.forEach { cap ->
                                val active = verifiedCaps.contains(cap)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = if (active) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                                        contentDescription = null,
                                        tint = if (active) ObsidianColors.StatusSuccess else ObsidianColors.TextMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column {
                                        Text(cap.displayName, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = if (active) "Verified by local GHOST runtime" else "${cap.description} (Pending GHOST runtime)",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Text("Verified Module Information", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            InfoLine("Installed Version", runtimeVersion)
                            InfoLine(
                                "Package Size",
                                if (totalModuleBytes > 0L) FormatUtils.formatFileSize(totalModuleBytes) else "0 B (Not Installed)"
                            )
                            InfoLine(
                                "Verified Artifacts",
                                "${matchingAssets.size} file(s)"
                            )
                            InfoLine("Execution Policy", "Strictly Offline On-Device Only")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GhostPillarTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    ObsidianCard(
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 6.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = null, tint = ObsidianColors.OrangeCore, modifier = Modifier.size(20.dp))
            Text(title, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = ObsidianColors.TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontSize = 10.sp), color = ObsidianColors.TextMuted)
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.TextSecondary)
        Text(value, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.TextPrimary)
    }
}
