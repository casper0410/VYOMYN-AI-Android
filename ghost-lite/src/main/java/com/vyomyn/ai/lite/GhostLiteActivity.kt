package com.vyomyn.ai.lite

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.feature.diagnostics.V1ScanPanel
import com.vyomyn.ai.ghost.v1.V1MediaWorkspace

class GhostLiteActivity : ComponentActivity() {
    private lateinit var policy:ResourcePolicyManager
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        policy=ResourcePolicyManager(applicationContext)
        policy.startMonitoring()
        val workspace=V1MediaWorkspace(ProjectStorageManager(applicationContext),policy)
        setContent {
            MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xffff8126))) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        Text("GHOST V1 Lite",style=MaterialTheme.typography.headlineSmall)
                        V1ScanPanel(workspace) { running ->
                            if(running)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                }
            }
        }
    }
    override fun onTrimMemory(level:Int) {
        super.onTrimMemory(level)
        if(::policy.isInitialized)policy.onTrimMemory(level)
    }
    override fun onDestroy() {
        if(::policy.isInitialized)policy.stopMonitoring()
        super.onDestroy()
    }
}
