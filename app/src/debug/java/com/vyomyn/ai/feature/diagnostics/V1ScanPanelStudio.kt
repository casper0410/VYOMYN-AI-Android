package com.vyomyn.ai.feature.diagnostics
import androidx.compose.runtime.Composable
import com.vyomyn.ai.app.di.AppContainer
@Composable
internal fun V1ScanPanel(container:AppContainer,onBusy:(Boolean)->Unit) =
    V1ScanPanel(container.ghostV1MediaWorkspace,onBusy)
