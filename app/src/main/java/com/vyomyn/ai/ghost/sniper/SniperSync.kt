package com.vyomyn.ai.ghost.sniper

import com.vyomyn.ai.ghost.beat.BeatSync
import com.vyomyn.ai.ghost.edit.MontagePlan
import com.vyomyn.ai.ghost.edit.MontageSpan
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

/** Source presentation clock, never counter detection wall time. Only qualified upstream
 * observations may enter as impacts. The recorded counter remains a separate observation. */
@Serializable
data class SniperImpact(
    val eventId: String,
    val sourceTick: Long,
    val uncertaintyTicks: Long,
    val evidenceId: String
)

/** A caller may certify disposable footage at the edges of an original EditNet span.
 * All other footage in that span is retained. Extension uses only adjacent source footage. */
@Serializable
data class SniperHandles(val headTicks: Long, val tailTicks: Long)

internal data class SniperRequest(
    val sourceSha256: String,
    val evidenceSha256: String,
    val impacts: List<SniperImpact> = emptyList(),
    val handles: Map<Int, SniperHandles> = emptyMap()
)

@Serializable
data class SniperSyncPlan(
    val revision: Long,
    val sourceSha256: String,
    val evidenceSha256: String,
    val musicAssetId: String,
    val pcmSha256: String,
    val impacts: List<SniperImpact>,
    val handles: Map<Int, SniperHandles>,
    val originalSpans: List<MontageSpan>,
    val shifts: List<Long>,
    val alignments: List<SniperAlignment>,
    val version: Int = 1
)

@Serializable
enum class SniperAnchor { SHOT_IMPACT, COUNTER_PROXY }

@Serializable
data class SniperAlignment(
    val eventId: String,
    val anchor: SniperAnchor,
    val sourceTick: Long,
    val outputTick: Long,
    val uncertaintyTicks: Long?,
    val cueTick: Long?,
    val cueKind: String?
)

internal object SniperSync {
    private const val MAX_SHIFT = 540_000L // 90 ms, at the original playback rate
    private const val MAX_ERROR = 300_000L // 50 ms for reporting the chosen cue
    private const val WEAK_ERROR = 120_000L // 20 ms for an ordinary beat
    private val digest = Regex("[a-f0-9]{64}")

    fun validateRequest(plan: MontagePlan, pts: LongArray?, request: SniperRequest) {
        require(request.sourceSha256 == plan.sourceSha256 && request.evidenceSha256 == plan.evidenceSha256)
        require(request.handles.keys.all { it in plan.spans.indices })
        require(request.handles.values.all { it.headTicks in 0..MAX_SHIFT && it.tailTicks in 0..MAX_SHIFT })
        require(request.impacts.distinctBy { it.eventId }.size == request.impacts.size)
        val events = plan.candidates.associateBy { it.id }
        val owners = plan.spans.flatMap { span -> span.eventIds.map { it to span } }.toMap()
        for (impact in request.impacts) {
            val event = requireNotNull(events[impact.eventId]) { "Unknown sniper impact event" }
            val span = owners.getValue(impact.eventId)
            require(!event.reviewRequired && impact.evidenceId.isNotBlank() && impact.evidenceId.length <= 256)
            require(impact.sourceTick in span.start until span.endExclusive &&
                impact.sourceTick <= event.firstChangedTick && impact.uncertaintyTicks in 0..MAX_ERROR)
            require(pts == null || pts.binarySearch(impact.sourceTick) >= 0) { "Impact must identify a source presentation frame" }
            require(impact.sourceTick - impact.uncertaintyTicks >= span.start &&
                impact.sourceTick + impact.uncertaintyTicks < span.endExclusive)
        }
    }

    fun targets(base: MontagePlan, impacts: List<SniperImpact>): List<BeatSync.Target> {
        val verified = impacts.associateBy { it.eventId }
        val candidates = base.candidates.associateBy { it.id }
        var cursor = 0L
        return buildList {
            for (span in base.spans) {
                if (cursor > 0) add(BeatSync.Target(cursor, false))
                for (id in span.eventIds) {
                    val event = candidates.getValue(id)
                    if (!event.reviewRequired) {
                        val impact = verified[id]
                        // A proxy may inform music selection but receives the lower cut reward.
                        add(BeatSync.Target(cursor + (impact?.sourceTick ?: event.firstChangedTick) - span.start,
                            impact != null))
                    }
                }
                cursor += span.endExclusive - span.start
            }
        }
    }

    private data class Cue(val tick: Long, val kind: String, val strength: Double) {
        fun score(tick: Long): Double {
            val error = abs(this.tick - tick)
            val limit = if (kind == "beat") WEAK_ERROR else MAX_ERROR
            return if (error >= limit) 0.0 else strength * (1 - error.toDouble() / limit)
        }
    }

    private fun cues(input: List<BeatSync.Cue>): List<Cue> = input.mapNotNull {
        if (!it.sec.isFinite() || it.sec !in 0.0..600.0 || !it.weight.isFinite() || it.weight <= 0.0)
            return@mapNotNull null
        val priority = when (it.kind) {
            "drop" -> 1.35
            "strong" -> 1.15
            "accent" -> 1.0
            "beat" -> .85
            else -> return@mapNotNull null
        }
        Cue((it.sec * BeatSync.CLOCK).roundToLong(), it.kind, priority * it.weight.coerceIn(.25, 1.25))
    }.sortedWith(compareBy<Cue> { it.tick }.thenBy { it.kind }.thenByDescending { it.strength })

    private fun legalShift(base: MontagePlan, index: Int, priorEnd: Long, shift: Long,
                           handles: SniperHandles?, impacts: List<SniperImpact>): Boolean {
        val span = base.spans[index]
        if (shift == 0L) return span.start >= priorEnd
        if (handles == null || impacts.isEmpty() || shift !in -handles.tailTicks..handles.headTicks) return false
        val left = span.start + shift
        val right = span.endExclusive + shift
        if (left < priorEnd || right > (base.spans.getOrNull(index + 1)?.start ?: base.sourceEnd)) return false
        return base.candidates.filter { it.id in span.eventIds }.all {
            left <= it.protectStartTick && right >= minOf(base.sourceEnd, it.protectEndExclusiveTick)
        } && impacts.all { left <= it.sourceTick - it.uncertaintyTicks && right > it.sourceTick + it.uncertaintyTicks }
    }

    fun compile(base: MontagePlan, pts: LongArray, request: SniperRequest, musicId: String,
                pcmSha256: String, mappedCues: List<BeatSync.Cue>, check: () -> Unit = {}): SniperSyncPlan {
        validateRequest(base, pts, request)
        require(musicId.isNotBlank() && pcmSha256.matches(digest))
        val music = cues(mappedCues)
        val candidates = base.candidates.associateBy { it.id }
        val alignments = mutableListOf<SniperAlignment>()
        var priorEnd = 0L
        var cursor = 0L
        val shifts = base.spans.mapIndexed { index, span ->
            check()
            val duration = span.endExclusive - span.start
            val localMusic = music.filter { it.tick in cursor until cursor + duration }
            val impacts = request.impacts.filter { it.eventId in span.eventIds }
            fun match(sourceTick: Long, shift: Long): Cue? {
                val tick = cursor + sourceTick - span.start - shift
                return localMusic.filter { abs(it.tick - tick) < MAX_ERROR }
                    .maxByOrNull { it.score(tick) }?.takeIf { it.score(tick) > 0 }
            }
            fun score(shift: Long): Double = impacts.sumOf { impact ->
                // The full uncertainty bracket should stay close to the cue.
                val t = cursor + impact.sourceTick - span.start - shift
                match(impact.sourceTick, shift)?.let { cue ->
                    minOf(cue.score(t - impact.uncertaintyTicks), cue.score(t + impact.uncertaintyTicks))
                } ?: 0.0
            } - .12 * abs(shift) / MAX_SHIFT
            val handles = request.handles[index]
            var shift = 0L
            var best = score(0)
            if (handles != null && impacts.isNotEmpty() && localMusic.isNotEmpty()) {
                var frame = pts.binarySearch(span.start - handles.tailTicks).let { if (it < 0) -it - 1 else it }
                while (frame < pts.size && pts[frame] <= span.start + handles.headTicks) {
                    val candidate = pts[frame++] - span.start
                    if (candidate != 0L && pts.binarySearch(span.endExclusive + candidate) >= 0 &&
                        legalShift(base, index, priorEnd, candidate, handles, impacts)) {
                        val value = score(candidate)
                        if (value > best + 1e-9) {
                            best = value
                            shift = candidate
                        }
                    }
                }
            }
            for (id in span.eventIds) {
                val event = candidates.getValue(id)
                if (event.reviewRequired) continue
                val impact = impacts.firstOrNull { it.eventId == id }
                val sourceTick = impact?.sourceTick ?: event.firstChangedTick
                val cue = match(sourceTick, shift)
                alignments += SniperAlignment(id, if (impact != null) SniperAnchor.SHOT_IMPACT else SniperAnchor.COUNTER_PROXY,
                    sourceTick, cursor + sourceTick - span.start - shift, impact?.uncertaintyTicks, cue?.tick, cue?.kind)
            }
            priorEnd = span.endExclusive + shift
            cursor += duration
            shift
        }
        return SniperSyncPlan(base.revision, base.sourceSha256, base.evidenceSha256, musicId, pcmSha256,
            request.impacts.toList(), request.handles.toSortedMap(), base.spans.toList(), shifts, alignments.toList())
    }

    fun apply(base: MontagePlan, pts: LongArray?, plan: SniperSyncPlan): MontagePlan {
        require(plan.version == 1 && plan.revision == base.revision && plan.originalSpans == base.spans &&
            plan.shifts.size == base.spans.size && plan.pcmSha256.matches(digest))
        require(plan.sourceSha256 == base.sourceSha256 && plan.evidenceSha256 == base.evidenceSha256)
        val request = SniperRequest(plan.sourceSha256, plan.evidenceSha256, plan.impacts, plan.handles)
        validateRequest(base, pts, request)
        var priorEnd = 0L
        return base.copy(spans = base.spans.mapIndexed { index, span ->
            val shift = plan.shifts[index]
            require(legalShift(base, index, priorEnd, shift, plan.handles[index],
                plan.impacts.filter { it.eventId in span.eventIds }))
            val start = span.start + shift
            val end = span.endExclusive + shift
            require(pts == null || (pts.binarySearch(start) >= 0 && pts.binarySearch(end) >= 0))
            priorEnd = end
            span.copy(start = start, endExclusive = end)
        })
    }
}
