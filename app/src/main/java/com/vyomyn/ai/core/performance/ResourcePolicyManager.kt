package com.vyomyn.ai.core.performance

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

enum class ThermalTier(val severityRank: Int, val label: String) {
    NOMINAL(0, "Nominal"),
    LIGHT(1, "Light"),
    MODERATE(2, "Moderate"),
    SEVERE(3, "Severe"),
    CRITICAL(4, "Critical"),
    EMERGENCY(5, "Emergency")
}

enum class UiWorkloadMode {
    IDLE_STATIC,
    SCROLL_OR_NAV,
    TIMELINE_DRAG_SCRUB,
    CONTROL_ANIMATION,
    VIDEO_PLAYBACK,
    BACKGROUND_EXPORT
}

data class ResourcePolicySnapshot(
    val supportedRefreshRatesHz: List<Float> = listOf(60f),
    val maxSupportedRefreshRateHz: Float = 60f,
    val hasArrSupport: Boolean = false,
    val batteryLevelPercent: Int = 100,
    val isCharging: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val thermalTier: ThermalTier = ThermalTier.NOMINAL,
    val thermalHeadroomForecast: Float? = null,
    val lowMemoryPressure: Boolean = false,
    val totalRamMb: Long = 4096L,
    val thumbnailMemoryCacheBytes: Int = 16 * 1024 * 1024,
    val allowSpeculativeThumbnails: Boolean = true,
    val allowOptionalProxyGeneration: Boolean = true,
    val shouldInterruptHeavyBackgroundWork: Boolean = false,
    val warnLowBatteryBeforeHeavyOp: Boolean = false,
    val recommendedPreviewMaxShortEdge: Int = 1080,
    val activeUiWorkload: UiWorkloadMode = UiWorkloadMode.IDLE_STATIC,
    val activePlaybackFps: Float = 0f,
    val targetUiRefreshRateHz: Float = 0f // 0f = system managed default
)

/**
 * Centralized automatic ResourcePolicyManager (Performance Manager).
 * Strictly automatic with zero user-facing performance modes.
 * Combines display modes (up to 144 Hz), thermal status + hysteresis, battery saver,
 * and memory pressure to govern refresh hints, cache budgets, and background work.
 * Never silently reduces final export resolution or FPS.
 */
class ResourcePolicyManager(
    private val context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val MAX_TARGET_UI_REFRESH_HZ = 144f
        const val THERMAL_RECOVERY_HYSTERESIS_MS = 15_000L
        const val CRITICALLY_LOW_BATTERY_PERCENT = 15
    }

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private var lastElevatedThermalTimestampMs: Long = 0L
    private var lastRawThermalTier: ThermalTier = ThermalTier.NOMINAL
    private var thermalListenerRegistered = false
    private var batteryReceiverRegistered = false

    private val _policy = MutableStateFlow(computeInitialSnapshot())
    val policy: StateFlow<ResourcePolicySnapshot> = _policy.asStateFlow()

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        onThermalStatusChanged(mapAndroidThermalStatus(status))
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            refreshSystemConditions()
        }
    }

    fun startMonitoring() {
        refreshSystemConditions()
        if (!thermalListenerRegistered) {
            runCatching {
                powerManager?.addThermalStatusListener(thermalListener)
                thermalListenerRegistered = true
            }
        }
        if (!batteryReceiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_BATTERY_CHANGED)
                    addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                }
                context.registerReceiver(batteryReceiver, filter)
                batteryReceiverRegistered = true
            }
        }
    }

    fun stopMonitoring() {
        if (thermalListenerRegistered) {
            runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
            thermalListenerRegistered = false
        }
        if (batteryReceiverRegistered) {
            runCatching { context.unregisterReceiver(batteryReceiver) }
            batteryReceiverRegistered = false
        }
    }

    fun setUiWorkload(mode: UiWorkloadMode, playbackFps: Float = 0f) {
        _policy.update { current ->
            val updated = current.copy(activeUiWorkload = mode, activePlaybackFps = playbackFps)
            updated.copy(targetUiRefreshRateHz = computeTargetRefreshRateHz(updated))
        }
    }

    fun onTrimMemory(level: Int) {
        val underPressure = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        _policy.update { current ->
            recomputeDerivedPolicies(current.copy(lowMemoryPressure = underPressure))
        }
    }

    /**
     * Exposed for deterministic thermal hysteresis evaluation & unit testing.
     */
    fun onThermalStatusChanged(rawTier: ThermalTier) {
        val now = clockMs()
        _policy.update { current ->
            val effectiveTier = applyThermalHysteresis(
                currentTier = current.thermalTier,
                incomingRawTier = rawTier,
                nowMs = now
            )
            recomputeDerivedPolicies(
                current.copy(
                    thermalTier = effectiveTier,
                    thermalHeadroomForecast = readThermalHeadroom()
                )
            )
        }
    }

    /**
     * Exposed for deterministic battery/power-saver policy evaluation & unit testing.
     */
    fun updateBatteryState(levelPercent: Int, charging: Boolean, powerSaveMode: Boolean) {
        _policy.update { current ->
            recomputeDerivedPolicies(
                current.copy(
                    batteryLevelPercent = levelPercent.coerceIn(0, 100),
                    isCharging = charging,
                    isPowerSaveMode = powerSaveMode
                )
            )
        }
    }

    fun refreshSystemConditions() {
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val rates = display?.supportedModes
            ?.map { it.refreshRate }
            ?.distinct()
            ?.sorted()
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(60f)
        val maxRate = rates.maxOrNull() ?: 60f
        val arrSupported = checkArrSupport(display)

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) ?: 100
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val pct = ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val powerSave = powerManager?.isPowerSaveMode ?: false
        val rawThermal = powerManager?.let { mapAndroidThermalStatus(it.currentThermalStatus) }
            ?: ThermalTier.NOMINAL

        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(2048L)

        _policy.update { current ->
            val effectiveThermal = applyThermalHysteresis(current.thermalTier, rawThermal, clockMs())
            recomputeDerivedPolicies(
                current.copy(
                    supportedRefreshRatesHz = rates,
                    maxSupportedRefreshRateHz = maxRate,
                    hasArrSupport = arrSupported,
                    batteryLevelPercent = pct,
                    isCharging = charging,
                    isPowerSaveMode = powerSave,
                    thermalTier = effectiveThermal,
                    thermalHeadroomForecast = readThermalHeadroom(),
                    lowMemoryPressure = memInfo.lowMemory,
                    totalRamMb = totalRamMb
                )
            )
        }
    }

    private fun applyThermalHysteresis(
        currentTier: ThermalTier,
        incomingRawTier: ThermalTier,
        nowMs: Long
    ): ThermalTier {
        lastRawThermalTier = incomingRawTier
        if (incomingRawTier.severityRank >= currentTier.severityRank) {
            if (incomingRawTier.severityRank >= ThermalTier.MODERATE.severityRank) {
                lastElevatedThermalTimestampMs = nowMs
            }
            return incomingRawTier
        }
        // Step down only after hysteresis cooldown has elapsed to avoid rapid mode thrashing
        return if (nowMs - lastElevatedThermalTimestampMs >= THERMAL_RECOVERY_HYSTERESIS_MS) {
            incomingRawTier
        } else {
            currentTier
        }
    }

    private fun recomputeDerivedPolicies(state: ResourcePolicySnapshot): ResourcePolicySnapshot {
        // Charging status NEVER overrides thermal protection per Astro Section 11.3
        val thermalConstrained = state.thermalTier.severityRank >= ThermalTier.MODERATE.severityRank
        val thermalSevere = state.thermalTier.severityRank >= ThermalTier.SEVERE.severityRank
        val thermalCritical = state.thermalTier.severityRank >= ThermalTier.CRITICAL.severityRank

        val maxHeap = Runtime.getRuntime().maxMemory().coerceAtLeast(128L * 1024L * 1024L)
        val baseCacheBytes = (maxHeap / 12L).coerceIn(8L * 1024L * 1024L, 32L * 1024L * 1024L).toInt()
        val thumbCache = when {
            state.lowMemoryPressure || thermalSevere -> baseCacheBytes / 2
            else -> baseCacheBytes
        }

        val previewShortEdge = when {
            thermalSevere || state.lowMemoryPressure || state.totalRamMb <= 4096L -> 720
            thermalConstrained || state.isPowerSaveMode -> 720
            else -> 1080
        }

        val updated = state.copy(
            thumbnailMemoryCacheBytes = thumbCache,
            allowSpeculativeThumbnails = !thermalSevere && !state.lowMemoryPressure && !state.isPowerSaveMode,
            allowOptionalProxyGeneration = !thermalConstrained && !state.isPowerSaveMode && !state.lowMemoryPressure,
            shouldInterruptHeavyBackgroundWork = thermalCritical,
            warnLowBatteryBeforeHeavyOp = !state.isCharging && state.batteryLevelPercent <= CRITICALLY_LOW_BATTERY_PERCENT,
            recommendedPreviewMaxShortEdge = previewShortEdge
        )
        return updated.copy(targetUiRefreshRateHz = computeTargetRefreshRateHz(updated))
    }

    fun computeTargetRefreshRateHz(state: ResourcePolicySnapshot): Float {
        // Never force maximum refresh rate permanently; yield to system at idle & during export
        if (state.activeUiWorkload == UiWorkloadMode.IDLE_STATIC ||
            state.activeUiWorkload == UiWorkloadMode.BACKGROUND_EXPORT
        ) {
            return 0f
        }

        // Video playback matches source cadence when possible
        if (state.activeUiWorkload == UiWorkloadMode.VIDEO_PLAYBACK && state.activePlaybackFps > 0f) {
            val clampedSource = state.activePlaybackFps.coerceIn(24f, 60f)
            return nearestSupportedRate(state.supportedRefreshRatesHz, clampedSource)
        }

        // Battery saver or severe thermal pressure caps refresh rate at 60 Hz
        if (state.isPowerSaveMode || state.thermalTier.severityRank >= ThermalTier.SEVERE.severityRank) {
            return 60f
        }

        val maxAllowed = when (state.thermalTier) {
            ThermalTier.MODERATE -> minOf(state.maxSupportedRefreshRateHz, 90f)
            else -> minOf(state.maxSupportedRefreshRateHz, MAX_TARGET_UI_REFRESH_HZ)
        }

        return when (state.activeUiWorkload) {
            UiWorkloadMode.TIMELINE_DRAG_SCRUB,
            UiWorkloadMode.CONTROL_ANIMATION,
            UiWorkloadMode.SCROLL_OR_NAV -> maxAllowed
            else -> 0f
        }
    }

    private fun nearestSupportedRate(supported: List<Float>, desired: Float): Float {
        if (supported.isEmpty()) return desired
        // Prefer exact integer multiple (e.g., 60 Hz for 30 fps) to minimize judder
        val exactMultiple = supported.firstOrNull { rate ->
            val ratio = rate / desired
            kotlin.math.abs(ratio - ratio.roundToInt()) < 0.05f && ratio >= 0.95f
        }
        return exactMultiple ?: supported.minByOrNull { kotlin.math.abs(it - desired) } ?: desired
    }

    private fun computeInitialSnapshot(): ResourcePolicySnapshot = recomputeDerivedPolicies(ResourcePolicySnapshot())

    private fun readThermalHeadroom(): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val h = powerManager?.getThermalHeadroom(10) ?: Float.NaN
            if (h.isNaN()) null else h
        }.getOrNull()
    }

    private fun checkArrSupport(display: Display?): Boolean {
        if (display == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false
        return runCatching {
            val method = Display::class.java.getMethod("hasArrSupport")
            (method.invoke(display) as? Boolean) ?: false
        }.getOrDefault(false)
    }

    private fun mapAndroidThermalStatus(status: Int): ThermalTier = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> ThermalTier.NOMINAL
        PowerManager.THERMAL_STATUS_LIGHT -> ThermalTier.LIGHT
        PowerManager.THERMAL_STATUS_MODERATE -> ThermalTier.MODERATE
        PowerManager.THERMAL_STATUS_SEVERE -> ThermalTier.SEVERE
        PowerManager.THERMAL_STATUS_CRITICAL -> ThermalTier.CRITICAL
        PowerManager.THERMAL_STATUS_EMERGENCY,
        PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalTier.EMERGENCY
        else -> ThermalTier.NOMINAL
    }
}
