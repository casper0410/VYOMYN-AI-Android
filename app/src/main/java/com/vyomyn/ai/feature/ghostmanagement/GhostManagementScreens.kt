package com.vyomyn.ai.feature.ghostmanagement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.vyomyn.ai.BuildConfig
import com.vyomyn.ai.feature.diagnostics.DeviceBenchmarkScreen
import com.vyomyn.ai.core.designsystem.ObsidianPrimaryButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.designsystem.GhostHoodEmblem
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.ObsidianTopBar
import com.vyomyn.ai.ghost.api.GhostModuleCategory
import com.vyomyn.ai.ghost.beat.Small0Music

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
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    if (BuildConfig.DEBUG && BuildConfig.DEVICE_DIAGNOSTICS && diagnostics) {
        DeviceBenchmarkScreen(container) { diagnostics = false }
        return
    }
    val scanner = container.ghostGateway.replayAnalyzer != null
    val running by container.ghostGateway.operationCoordinator.isOperationActive.collectAsStateWithLifecycle()
    val resources by container.resourcePolicyManager.policy.collectAsStateWithLifecycle()
    val active by container.exportCoordinator.globalActiveJob.collectAsStateWithLifecycle()
    val items = listOf(
        "CounterNet and HUDGuard" to if (scanner) "Available offline. CounterNet verifies its weights when a scan starts."
            else "Unavailable in this build",
        "POVGuard" to if (scanner) "Search & Destroy uses the player name selected at import." else "Unavailable in this build",
        "Adaptive gameplay scanner" to when {
            !scanner -> "Disabled in this build"
            running -> "Analyzing replay"
            active != null -> "Unavailable during export"
            resources.shouldInterruptHeavyBackgroundWork -> "Paused for temperature"
            else -> "Available for supported Match Replay HUD layouts"
        },
        "LifeGuard and DamageGuard" to if (scanner) "Unqualified pixel extraction · disabled" else "Disabled in this build",
        "EditNet" to if (scanner) "Builds a montage from supported gameplay highlights" else "Requires replay analysis",
        "BeatSync DSP" to "Available offline for music timing and stereo mixing",
        "Beat This! Small0" to if (Small0Music.enabled)
            "Included. Used when a new soundtrack qualifies. DSP is the fallback." else "DSP-only build",
        "SniperSync" to if (scanner) "Requires a verified shot impact and a compatible music beat." else "Requires replay analysis",
        "Gemma 4 E4B and LiteRT-LM" to if (container.montageService.gemmaInstalled())
            "Model installed. Auto Studio reports whether Gemma contributed to each montage."
            else "Model absent. Native creative editing is available.",
        "Creative Director" to "Applies validated transition and accent choices to the montage",
        "Asset Intelligence" to "Offline · CC0 particles and procedural fallback"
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
                        Text("On-device editing capabilities")
                    }
                }
                if (BuildConfig.DEBUG && BuildConfig.DEVICE_DIAGNOSTICS) item {
                    ObsidianPrimaryButton("Device benchmarks", { diagnostics = true }, Modifier.fillMaxWidth())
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
