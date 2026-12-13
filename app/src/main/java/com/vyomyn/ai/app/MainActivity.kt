package com.vyomyn.ai.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vyomyn.ai.VyomynApplication
import com.vyomyn.ai.app.navigation.VyomynNavHost
import com.vyomyn.ai.core.designsystem.ObsidianTheme
import com.vyomyn.ai.core.performance.AdaptiveRefreshRateController
import com.vyomyn.ai.data.preferences.UserPreferences

class MainActivity : ComponentActivity() {

    private val appContainer
        get() = (application as VyomynApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            val prefs by appContainer.preferencesRepository.preferences.collectAsStateWithLifecycle(
                initialValue = UserPreferences()
            )
            val policySnapshot by appContainer.resourcePolicyManager.policy.collectAsStateWithLifecycle()

            // Automatically apply adaptive refresh rate hints (up to 144 Hz) from ResourcePolicyManager
            LaunchedEffect(
                policySnapshot.targetUiRefreshRateHz,
                policySnapshot.activeUiWorkload,
                policySnapshot.thermalTier,
                policySnapshot.batteryLevelPercent
            ) {
                AdaptiveRefreshRateController.applyPolicyToWindow(
                    activity = this@MainActivity,
                    rootView = window.decorView,
                    snapshot = policySnapshot
                )
            }

            ObsidianTheme(hapticsEnabled = prefs.hapticsEnabled) {
                VyomynNavHost(container = appContainer)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        appContainer.onAppBackgrounded()
    }
}
