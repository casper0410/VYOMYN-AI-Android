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

@Composable
fun GhostEngineScreen(container: AppContainer, onBack: () -> Unit, onOpenModelManagement: () -> Unit) {
    EngineStatus(container, onBack)
}

@Composable
fun GhostModelManagementScreen(container: AppContainer, onBack: () -> Unit, onOpenModuleDetails: (GhostModuleCategory) -> Unit) {
    EngineStatus(container, onBack)
}

@Composable
fun GhostModelDetailsScreen(category: GhostModuleCategory, container: AppContainer, onBack: () -> Unit) {
    EngineStatus(container, onBack)
}

@Composable
private fun EngineStatus(container: AppContainer, onBack: () -> Unit) {
    val scanner = container.ghostGateway.replayAnalyzer != null
    val running by container.ghostGateway.operationCoordinator.isOperationActive.collectAsStateWithLifecycle()
    val resources by container.resourcePolicyManager.policy.collectAsStateWithLifecycle()
    val active by container.exportCoordinator.globalActiveJob.collectAsStateWithLifecycle()
    val items = listOf(
        "CounterNet and HUDGuard" to if (scanner) "Integrated · offline. Model verified on scan." else "Disabled in this build",
        "Adaptive gameplay scanner" to when {
            !scanner -> "Disabled in this build"
            running -> "Analyzing replay"
            active != null -> "Unavailable during export"
            resources.shouldInterruptHeavyBackgroundWork -> "Paused for temperature"
            else -> "Experimental · single-player CODM"
        },
        "LifeGuard and DamageGuard" to if (scanner) "Unqualified pixel extraction · disabled" else "Disabled in this build",
        "EditNet" to if (scanner) "Integrated · experimental montage preview" else "Disabled without replay evidence",
        "Smooth transitions" to "Pending qualification · Auto Studio uses straight cuts",
        "BeatSync" to "Pending · music plays from the start",
        "Creative Director" to "Pending integration",
        "Asset Intelligence" to "Pending integration"
    )
    ObsidianScreenBackground {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
            .widthIn(max = ObsidianDimensions.MaxContentWidth).align(Alignment.Center)
            .padding(horizontal = ObsidianDimensions.ScreenHorizontalPadding)) {
            ObsidianTopBar(title = "GHOST Engine", onBack = onBack)
            LazyColumn(Modifier.testTag("ghost_engine_screen"), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 16.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        GhostHoodEmblem(size = 60.dp, withLayeredPlate = true)
                        Text("On-device research build · review candidates before export")
                    }
                }
                items(items) { (name, detail) ->
                    ObsidianCard(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            Text(detail, color = ObsidianColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}
