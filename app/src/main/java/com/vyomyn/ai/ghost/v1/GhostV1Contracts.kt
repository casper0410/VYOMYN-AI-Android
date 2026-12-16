package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.CounterObservation
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.edit.MontagePlan
import kotlinx.serialization.json.JsonObject

internal val sha256Pattern = Regex("[a-f0-9]{64}")

/** The adapter receives this tensor in upright RGB before the frozen per-channel normalization. */
internal object CounterNetV3Contract {
    const val SHA256 = "bb697ae7781c3109b995fbc0905da51e69d1bbb05b294bafc5673efb044cae5a"
    const val SIGNATURE = "serving_default"
    const val INPUT = "rgb"
    const val WIDTH = 100
    const val HEIGHT = 43
    const val RGB_BYTES = WIDTH * HEIGHT * 3
    const val STD_FLOOR = .03f
    val headSizes = mapOf("centre" to 10, "length" to 2, "left" to 10, "right" to 10)
}

internal data class CounterNetRead(val value: Int, val lengthIndex: Int, val reliable: Boolean) {
    init { require(lengthIndex in 0..1 && value in 0..(if (lengthIndex == 0) 9 else 99)) }
}

/** Called synchronously on the scanner's single worker. The caller owns the reused RGB buffer. */
internal interface CounterNetV3Port : AutoCloseable {
    fun read(rgb: ByteArray): CounterNetRead
}

internal data class HudRead(val ratio: Float, val visible: Boolean) {
    init { require(ratio.isFinite() && ratio >= 0f) }
}

internal fun interface HudGuardPort {
    fun observe(rgb: ByteArray): HudRead
}

internal enum class PovOwnership { SELECTED_PLAYER, OTHER_PLAYER, UNKNOWN }

/** Display-relative, borrowed for a single call. Native PTS is in microseconds. */
internal interface BorrowedReplayFrame {
    val ptsUs: Long
    fun copyRgb(region: HudRegion, width: Int, height: Int, destination: ByteArray)
}

internal fun interface PovGuardPort {
    fun observe(frame: BorrowedReplayFrame): PovOwnership
}

/** Retain no-read and contradictory observations. Ownership is independent of HUD visibility. */
internal data class V1CounterTimelineInput(
    val source: V1Source,
    val baseline: List<CounterObservation>,
    val dense: List<CounterObservation>,
    val ownedRanges: List<PovRange>?
)

internal fun interface CounterTimelinePort {
    suspend fun reconcile(input: V1CounterTimelineInput): ReplayEvidence
}

internal data class V1Source(
    val asset: MediaAssetRef,
    val contentSha256: String,
    val displayWidth: Int,
    val displayHeight: Int
) {
    init {
        require(asset.kind == MediaAssetKind.VIDEO && !asset.isMissing)
        require(contentSha256.matches(sha256Pattern) && displayWidth > 0 && displayHeight > 0)
    }
}

internal data class V1ReplayInput(
    val source: V1Source,
    val evidence: ReplayEvidence,
    val evidenceSha256: String
) {
    init {
        require(evidenceSha256.matches(sha256Pattern) && evidence.sourceSha256 == source.contentSha256)
        require(evidence.modelSha256 == CounterNetV3Contract.SHA256)
        require(evidence.schema == "ghost.replay/1" && evidence.authority == "review_only")
        require(evidence.clockHz.toLong() == V1OutputClock.TICKS_PER_SECOND && evidence.ptsTimeBase == "1/1000000")
    }
}

internal fun interface EditNetPort {
    suspend fun plan(input: V1ReplayInput, outputRevision: Long): MontagePlan
}

internal data class V1PlanInput(val replay: V1ReplayInput, val plan: MontagePlan) {
    init {
        require(plan.revision > 0 && plan.assetId == replay.source.asset.id)
        require(plan.sourceSha256 == replay.source.contentSha256 && plan.evidenceSha256 == replay.evidenceSha256)
        require(plan.modelSha256 == CounterNetV3Contract.SHA256 && plan.clockHz == replay.evidence.clockHz)
        require(plan.sourceEnd == V1OutputClock.usToTicks(replay.evidence.durationUs))
    }
}

internal enum class V1PlanStage { COLORNET_RICH_COLORS, ELT, ADAPTIVE_DIRECTIONAL_MOTION_BLUR, AUDIONET, NATIVE_RENDER }

/** Each supplied algorithm defines its schema and native adapter. The payload is data only. */
internal data class V1StagePlan(
    val stage: V1PlanStage,
    val schema: String,
    val revision: Long,
    val evidenceSha256: String,
    val timelineSha256: String,
    val body: JsonObject
) {
    init {
        require(schema.isNotBlank() && revision > 0)
        require(evidenceSha256.matches(sha256Pattern) && timelineSha256.matches(sha256Pattern))
    }

    fun requireBoundTo(expected: V1PlanStage, input: V1PlanInput, expectedTimelineSha256: String) {
        require(stage == expected && revision == input.plan.revision &&
            evidenceSha256 == input.replay.evidenceSha256 && timelineSha256 == expectedTimelineSha256) {
            "Stage plan belongs to another module, source evidence or timeline revision"
        }
    }
}

internal fun interface RichColorsPort {
    suspend fun plan(input: V1PlanInput): V1StagePlan
}

internal fun interface EditingIntelligencePort {
    suspend fun plan(input: V1PlanInput, recentEdits: List<CreativeHistoryEntry>): V1StagePlan
}

internal fun interface DirectionalMotionBlurPort {
    suspend fun plan(input: V1PlanInput): V1StagePlan
}

internal fun interface AudioNetPort {
    suspend fun plan(input: V1PlanInput, selectedAudio: MediaAssetRef?): V1StagePlan
}
