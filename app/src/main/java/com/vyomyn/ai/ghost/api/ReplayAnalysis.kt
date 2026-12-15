package com.vyomyn.ai.ghost.api

import com.vyomyn.ai.domain.model.MediaAssetRef
import kotlinx.serialization.Serializable

/** Separate from verified montage capabilities. Only accepts an explicitly scoped local replay. */
fun interface ReplayAnalyzer {
    val calibration: ReplayCalibration? get() = null

    suspend fun analyzeCalibrated(
        projectId: String, asset: MediaAssetRef, profile: ReplayHudProfile, adaptive: Boolean,
        progress: (String, Float) -> Unit
    ): ReplayEvidence = error("Replay calibration is unavailable")

    suspend fun analyze(
        projectId: String,
        asset: MediaAssetRef,
        singlePlayerImmersive: Boolean,
        adaptive: Boolean,
        progress: (String, Float) -> Unit
    ): ReplayEvidence
}

@Serializable
data class CounterObservation(
    val frame: Int,
    val ptsUs: Long,
    val tick: Long,
    val hudRatio: Float,
    val raw: Int?,
    val layoutIndex: Int?,
    val corrected: Int? = raw,
    val window: Int? = null,
    val povOwned: Boolean? = null
)

@Serializable
data class ReviewWindow(val start: Long, val endInclusive: Long, val reasons: List<String>)

/** Sparse, display-relative measurements from the gameplay area. */
@Serializable
data class CreativeSample(
    val tick: Long,
    val movement: Float,
    val dark: Float,
    val mid: Float,
    val light: Float,
    val saturation: Float,
    val sceneChange: Boolean,
    val redBlueCast: Float = 0f,
    val greenCast: Float = 0f
)

/** Half-open interval of consecutive decoded frames with a matching player name. */
@Serializable
data class PovRange(val start: Long, val endExclusive: Long)

internal fun List<PovRange>.ownedAt(tick: Long): PovRange? {
    val index = binarySearchBy(tick) { it.start }.let { if (it < 0) -it - 2 else it }
    return getOrNull(index)?.takeIf { tick < it.endExclusive }
}

@Serializable
data class CounterChange(
    val id: String,
    val before: Int,
    val after: Int,
    val previousReadTick: Long,
    val firstChangedTick: Long,
    val lastSupportTick: Long?,
    val supportFrames: Int,
    val status: String,
    val reviewRequired: Boolean,
    val protectStartTick: Long,
    val protectEndExclusiveTick: Long
)

@Serializable
data class ReplayDiagnostics(
    val decoder: String,
    val hardware: Boolean,
    val color: String,
    val duplicates: Int,
    val inferenceCalls: Int,
    val inferenceMs: Long,
    val baselineMs: Long,
    val adaptiveMs: Long,
    val elapsedMs: Long
)

/** Step 57.2 input evidence only. Timing uncertainty is retained separately from display PTS. */
@Serializable
data class ReplayEvidence(
    val sourceSha256: String,
    val modelSha256: String,
    val rotationDegrees: Int,
    val durationUs: Long,
    val framePtsUs: LongArray,
    val baseline: List<CounterObservation>,
    val windows: List<ReviewWindow>,
    val adaptiveEnabled: Boolean,
    val dense: List<CounterObservation>,
    val candidates: List<CounterChange>,
    val issues: List<CounterChange>,
    val diagnostics: ReplayDiagnostics,
    val schema: String = "ghost.replay/1",
    val clockHz: Int = 6_000_000,
    val ptsTimeBase: String = "1/1000000",
    val authority: String = "review_only",
    val counterRegion: HudRegion? = null,
    val povRegion: HudRegion? = null,
    val povTimeUs: Long? = null,
    val ownedPovRanges: List<PovRange>? = null,
    val qualificationVersion: Int = 0,
    val creativeSamples: List<CreativeSample> = emptyList()
)
