package com.vyomyn.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.core.performance.ResourcePolicySnapshot
import com.vyomyn.ai.core.performance.ThermalTier
import com.vyomyn.ai.core.performance.UiWorkloadMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResourcePolicyManagerTest {

    @Test
    fun adaptiveRefreshRate_supportsUpTo144HzAndYieldsAtIdleOrExport() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val mgr = ResourcePolicyManager(context)

        val display144 = ResourcePolicySnapshot(
            supportedRefreshRatesHz = listOf(60f, 90f, 120f, 144f),
            maxSupportedRefreshRateHz = 144f,
            thermalTier = ThermalTier.NOMINAL
        )

        // Active timeline scrub on 144 Hz display targets 144 Hz automatically
        assertEquals(
            144f,
            mgr.computeTargetRefreshRateHz(display144.copy(activeUiWorkload = UiWorkloadMode.TIMELINE_DRAG_SCRUB)),
            0.01f
        )

        // Idle & Background Export yield to system default (0f), never forcing permanent 144 Hz
        assertEquals(0f, mgr.computeTargetRefreshRateHz(display144.copy(activeUiWorkload = UiWorkloadMode.IDLE_STATIC)), 0.01f)
        assertEquals(0f, mgr.computeTargetRefreshRateHz(display144.copy(activeUiWorkload = UiWorkloadMode.BACKGROUND_EXPORT)), 0.01f)

        // 30 fps playback matches integer multiple 60 Hz rather than 144 Hz
        assertEquals(
            60f,
            mgr.computeTargetRefreshRateHz(
                display144.copy(activeUiWorkload = UiWorkloadMode.VIDEO_PLAYBACK, activePlaybackFps = 30f)
            ),
            0.01f
        )

        // Moderate thermal steps down to 90 Hz cap; Severe or Battery Saver caps at 60 Hz
        assertEquals(
            90f,
            mgr.computeTargetRefreshRateHz(
                display144.copy(activeUiWorkload = UiWorkloadMode.SCROLL_OR_NAV, thermalTier = ThermalTier.MODERATE)
            ),
            0.01f
        )
        assertEquals(
            60f,
            mgr.computeTargetRefreshRateHz(
                display144.copy(activeUiWorkload = UiWorkloadMode.SCROLL_OR_NAV, isPowerSaveMode = true)
            ),
            0.01f
        )
    }

    @Test
    fun thermalHysteresis_preventsRapidThrashing_andChargingNeverOverridesThermalProtection() {
        val context: Context = ApplicationProvider.getApplicationContext()
        var nowMs = 10_000L
        val mgr = ResourcePolicyManager(context, clockMs = { nowMs })

        // Plug in charger — charging must NOT disable thermal protection
        mgr.updateBatteryState(levelPercent = 90, charging = true, powerSaveMode = false)

        mgr.onThermalStatusChanged(ThermalTier.SEVERE)
        assertEquals(ThermalTier.SEVERE, mgr.policy.value.thermalTier)
        assertFalse(mgr.policy.value.allowSpeculativeThumbnails)

        // Only 5 seconds later, raw thermal dips to NOMINAL — hysteresis holds SEVERE
        nowMs += 5_000L
        mgr.onThermalStatusChanged(ThermalTier.NOMINAL)
        assertEquals(ThermalTier.SEVERE, mgr.policy.value.thermalTier)

        // After 15s hysteresis cooldown elapses, recovery succeeds
        nowMs += ResourcePolicyManager.THERMAL_RECOVERY_HYSTERESIS_MS
        mgr.onThermalStatusChanged(ThermalTier.NOMINAL)
        assertEquals(ThermalTier.NOMINAL, mgr.policy.value.thermalTier)
        assertTrue(mgr.policy.value.allowSpeculativeThumbnails)

        // Critical thermal triggers heavy background work interruption even while charging
        mgr.onThermalStatusChanged(ThermalTier.CRITICAL)
        assertTrue(mgr.policy.value.shouldInterruptHeavyBackgroundWork)
        assertTrue(mgr.policy.value.isCharging)
    }

    @Test
    fun lowBatteryWarning_onlyTriggersWhenUnpluggedBelowThreshold() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val mgr = ResourcePolicyManager(context)

        mgr.updateBatteryState(levelPercent = 12, charging = false, powerSaveMode = false)
        assertTrue(mgr.policy.value.warnLowBatteryBeforeHeavyOp)

        mgr.updateBatteryState(levelPercent = 12, charging = true, powerSaveMode = false)
        assertFalse(mgr.policy.value.warnLowBatteryBeforeHeavyOp)
    }
}
