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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

enum class ThermalTier(val severityRank: Int, val label: String) {
    NOMINAL(0, "Nominal"),
    LIGHT(1, "Light"),
    MODERATE(2, "Moderate"),
    SEVERE(3, "Severe"),
    CRITICAL(4, "Critical"),
    EMERGENCY(5, "Emergency")
}

enum class UiWorkloadMode(val priority: Int) {
    IDLE_STATIC(0),
    BACKGROUND_EXPORT(1),
    VIDEO_PLAYBACK(2),
    SCROLL_OR_NAV(3),
    NAVIGATION_TRANSITION(4),
    CONTROL_ANIMATION(5),
    TIMELINE_DRAG_SCRUB(6)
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
    val thumbnailMemoryCacheBytes: Int = 12 * 1024 * 1024,
    val allowSpeculativeThumbnails: Boolean = true,
    val allowOptionalProxyGeneration: Boolean = true,
    val shouldInterruptHeavyBackgroundWork: Boolean = false,
    val warnLowBatteryBeforeHeavyOp: Boolean = false,
    val recommendedPreviewMaxShortEdge: Int = 1080,
    val activeUiWorkload: UiWorkloadMode = UiWorkloadMode.IDLE_STATIC,
    val activePlaybackFps: Float = 0f,
    val targetUiRefreshRateHz: Float = 0f // 0f = system managed default
) {
    val lowBatteryWarningRequired: Boolean get() = warnLowBatteryBeforeHeavyOp
}

/**
 * Centralized automatic ResourcePolicyManager (Performance Manager) (Audit P2, P3, P4).
 *
 * Strictly automatic with zero user-facing performance modes:
 * - Multi-lease refresh interaction aggregator so scroll, navigation transitions, control animations,
 *   timeline scrub, video playback, and background export never clobber one another (P4).
 * - Thermal/battery caps ALWAYS supersede playback cadence and high-refresh hints (P3, P4).
 * - Charging status NEVER overrides thermal protection (P3).
 * - Scheduled 15 s hysteresis recovery timer automatically steps down once thermal cooldown completes (P3).
 * - Live DisplayManager.DisplayListener updates supported display rates dynamically (P4).
 * - Never silently reduces final export resolution or FPS.
 */
class ResourcePolicyManager(
    private val context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val schedulerDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    companion object {
        const val MAX_TARGET_UI_REFRESH_HZ = 144f
        const val THERMAL_RECOVERY_HYSTERESIS_MS = 15_000L
        const val CRITICALLY_LOW_BATTERY_PERCENT = 15
        private const val LEGACY_LEASE_ID = "default_workload_lease"
    }

    private data class RefreshLease(
        val mode: UiWorkloadMode,
        val playbackFps: Float
    )

    // A UI refresh lease is not a codec lease. Hold this through native cleanup.
    internal val mediaStage = kotlinx.coroutines.sync.Mutex()
    @Volatile internal var exportPending = false

    internal fun lowExportMemory(): Boolean {
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        val info = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(info)
        return info.lowMemory || policy.value.lowMemoryPressure || available < 32L * 1024 * 1024
    }

    private val scope = CoroutineScope(SupervisorJob() + schedulerDispatcher)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private val activeLeases = ConcurrentHashMap<String, RefreshLease>()
    private val timedLeaseJobs = ConcurrentHashMap<String, Job>()
    private var thermalRecoveryJob: Job? = null

    @Volatile
    private var lastElevatedThermalTimestampMs: Long = 0L
    @Volatile
    private var lastRawThermalTier: ThermalTier = ThermalTier.NOMINAL
    private var thermalListenerRegistered = false
    private var batteryReceiverRegistered = false
    private var displayListenerRegistered = false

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

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshDisplayModesOnly()
        override fun onDisplayRemoved(displayId: Int) = refreshDisplayModesOnly()
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) refreshDisplayModesOnly()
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
        if (!displayListenerRegistered) {
            runCatching {
                displayManager?.registerDisplayListener(displayListener, null)
                displayListenerRegistered = true
            }
        }
    }

    fun stopMonitoring() {
        thermalRecoveryJob?.cancel()
        thermalRecoveryJob = null
        timedLeaseJobs.values.forEach { it.cancel() }
        timedLeaseJobs.clear()
        if (thermalListenerRegistered) {
            runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
            thermalListenerRegistered = false
        }
        if (batteryReceiverRegistered) {
            runCatching { context.unregisterReceiver(batteryReceiver) }
            batteryReceiverRegistered = false
        }
        if (displayListenerRegistered) {
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            displayListenerRegistered = false
        }
    }

    /**
     * Multi-lease API (Audit P4): concurrent components acquire/release named leases without clobbering
     * one another. Highest-priority active lease determines the current UI workload.
     */
    fun acquireRefreshLease(
        leaseId: String,
        mode: UiWorkloadMode,
        playbackFps: Float = 0f
    ) {
        if (mode == UiWorkloadMode.IDLE_STATIC) {
            releaseRefreshLease(leaseId)
            return
        }
        timedLeaseJobs.remove(leaseId)?.cancel()
        activeLeases[leaseId] = RefreshLease(mode, playbackFps)
        recomputeWorkloadFromLeases()
    }

    fun releaseRefreshLease(leaseId: String) {
        timedLeaseJobs.remove(leaseId)?.cancel()
        activeLeases.remove(leaseId)
        recomputeWorkloadFromLeases()
    }

    fun acquireTimedRefreshLease(
        leaseId: String,
        mode: UiWorkloadMode,
        durationMs: Long,
        playbackFps: Float = 0f
    ) {
        acquireRefreshLease(leaseId, mode, playbackFps)
        timedLeaseJobs[leaseId] = scope.launch {
            delay(durationMs.coerceIn(100L, 5_000L))
            activeLeases.remove(leaseId)
            timedLeaseJobs.remove(leaseId)
            recomputeWorkloadFromLeases()
        }
    }

    /** Legacy convenience API wired to a dedicated default lease for full compatibility. */
    fun setUiWorkload(mode: UiWorkloadMode, playbackFps: Float = 0f) {
        if (mode == UiWorkloadMode.IDLE_STATIC) {
            releaseRefreshLease(LEGACY_LEASE_ID)
        } else {
            acquireRefreshLease(LEGACY_LEASE_ID, mode, playbackFps)
        }
    }

    private fun recomputeWorkloadFromLeases() {
        val dominant = activeLeases.values.maxByOrNull { it.mode.priority }
        val mode = dominant?.mode ?: UiWorkloadMode.IDLE_STATIC
        val fps = dominant?.playbackFps ?: 0f
        _policy.update { current ->
            val updated = current.copy(activeUiWorkload = mode, activePlaybackFps = fps)
            updated.copy(targetUiRefreshRateHz = computeTargetRefreshRateHz(updated))
        }
    }

    fun onTrimMemory(level: Int) {
        val underPressure = level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        _policy.update { current ->
            recomputeDerivedPolicies(current.copy(lowMemoryPressure = underPressure))
        }
    }

    /**
     * Evaluates incoming thermal tier with 15 s hysteresis cooldown AND schedules automatic
     * re-evaluation when cooldown expires so recovery never requires a second callback (Audit P3).
     */
    fun onThermalStatusChanged(rawTier: ThermalTier) {
        val now = clockMs()
        var pendingCooldownMs: Long? = null
        _policy.update { current ->
            val effectiveTier = applyThermalHysteresis(
                currentTier = current.thermalTier,
                incomingRawTier = rawTier,
                nowMs = now
            )
            if (rawTier.severityRank < effectiveTier.severityRank) {
                val elapsed = (now - lastElevatedThermalTimestampMs).coerceAtLeast(0L)
                pendingCooldownMs = (THERMAL_RECOVERY_HYSTERESIS_MS - elapsed).coerceAtLeast(50L)
            }
            recomputeDerivedPolicies(
                current.copy(
                    thermalTier = effectiveTier,
                    thermalHeadroomForecast = readThermalHeadroom()
                )
            )
        }
        val waitMs = pendingCooldownMs
        if (waitMs != null) {
            scheduleThermalRecoveryCheck(waitMs)
        } else {
            thermalRecoveryJob?.cancel()
            thermalRecoveryJob = null
        }
    }

    private fun scheduleThermalRecoveryCheck(delayMs: Long) {
        thermalRecoveryJob?.cancel()
        thermalRecoveryJob = scope.launch {
            delay(delayMs)
            evaluatePendingThermalRecovery()
        }
    }

    /**
     * Re-evaluates deferred thermal recovery using current [clockMs] — callable both by the
     * scheduled recovery timer and deterministically by unit tests.
     */
    fun evaluatePendingThermalRecovery() {
        val now = clockMs()
        _policy.update { current ->
            val effective = applyThermalHysteresis(current.thermalTier, lastRawThermalTier, now)
            if (effective == current.thermalTier) {
                current
            } else {
                recomputeDerivedPolicies(
                    current.copy(
                        thermalTier = effective,
                        thermalHeadroomForecast = readThermalHeadroom()
                    )
                )
            }
        }
    }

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

    private fun refreshDisplayModesOnly() {
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val rates = display?.supportedModes
            ?.map { it.refreshRate }
            ?.distinct()
            ?.sorted()
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(60f)
        val maxRate = rates.maxOrNull() ?: 60f
        val arrSupported = checkArrSupport(display)
        _policy.update { current ->
            val updated = current.copy(
                supportedRefreshRatesHz = rates,
                maxSupportedRefreshRateHz = maxRate,
                hasArrSupport = arrSupported
            )
            updated.copy(targetUiRefreshRateHz = computeTargetRefreshRateHz(updated))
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
        val baseCacheBytes = (maxHeap / 12L).coerceIn(8L * 1024L * 1024L, 24L * 1024L * 1024L).toInt()
        val thumbCache = when {
            state.lowMemoryPressure || thermalSevere -> (baseCacheBytes / 2).coerceAtLeast(4 * 1024 * 1024)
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

        // Compute strict thermal/battery ceiling FIRST so playback cadence NEVER exceeds safety caps (Audit P4)
        val safetyCapHz = when {
            state.isPowerSaveMode || state.thermalTier.severityRank >= ThermalTier.SEVERE.severityRank -> 60f
            state.thermalTier == ThermalTier.MODERATE -> minOf(state.maxSupportedRefreshRateHz, 90f)
            else -> minOf(state.maxSupportedRefreshRateHz, MAX_TARGET_UI_REFRESH_HZ)
        }

        // Video playback matches source cadence within safetyCapHz
        if (state.activeUiWorkload == UiWorkloadMode.VIDEO_PLAYBACK && state.activePlaybackFps > 0f) {
            val clampedSource = state.activePlaybackFps.coerceIn(24f, safetyCapHz)
            val eligibleRates = state.supportedRefreshRatesHz.filter { it <= safetyCapHz + 0.5f }
            val matched = nearestSupportedRate(eligibleRates.ifEmpty { listOf(safetyCapHz) }, clampedSource)
            return minOf(matched, safetyCapHz)
        }

        return when (state.activeUiWorkload) {
            UiWorkloadMode.TIMELINE_DRAG_SCRUB,
            UiWorkloadMode.CONTROL_ANIMATION,
            UiWorkloadMode.NAVIGATION_TRANSITION,
            UiWorkloadMode.SCROLL_OR_NAV -> safetyCapHz
            else -> 0f
        }
    }

    private fun nearestSupportedRate(supported: List<Float>, desired: Float): Float {
        if (supported.isEmpty()) return desired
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
