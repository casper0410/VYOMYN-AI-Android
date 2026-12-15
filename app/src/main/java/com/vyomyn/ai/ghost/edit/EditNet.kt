package com.vyomyn.ai.ghost.edit

import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.CreativeSample
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.api.ownedAt
import com.vyomyn.ai.ghost.sniper.SniperImpact
import kotlinx.serialization.Serializable

@Serializable
data class MontageSpan(val start: Long, val endExclusive: Long, val eventIds: List<String>)

@Serializable
data class MontagePlan(
    val assetId: String, val sourceSha256: String, val evidenceSha256: String,
    val modelSha256: String, val sourceEnd: Long, val revision: Long,
    val candidates: List<CounterChange>, val spans: List<MontageSpan>,
    val policy: String = "editnet/52.4.2", val clockHz: Int = 6_000_000,
    val ownedPovRanges: List<PovRange>? = null,
    val scanReview: ScanReviewDecision? = null,
    val grades: List<ColorGradeSettings> = emptyList()
)

/** Port of ghost.py short_policy, generate, decide and the independent frame sweep.
 * Only trusted callers may supply verified sequence locks, partitions or positive context.
 * No music, duration target, predicted action time or frame-rate assumption enters the policy.
 */
internal object EditNet {
    const val MODEL = "bb697ae7781c3109b995fbc0905da51e69d1bbb05b294bafc5673efb044cae5a"
    const val H = 6_000_000L
    private const val QUALIFIED_POLICY = "editnet/52.4.3"
    private const val CONTEXTUAL_POLICY = "editnet/52.4.4"
    private val sha = Regex("[a-f0-9]{64}")
    data class Event(
        val id: String, val prior: Long, val change: Long, val last: Long?, val review: Boolean,
        val protectStart: Long = prior, val protectEnd: Long = (last ?: change) + 1
    )
    data class Window(val start: Long, val end: Long)
    data class Context(
        val alive: List<LongRange> = emptyList(), val dead: Set<String> = emptySet(),
        val cues: List<Long> = emptyList(), val barriers: Set<Int> = emptySet(),
        val locks: List<Window> = emptyList(), val partitions: Set<Long> = emptySet(),
        val ownedPovRanges: List<PovRange>? = null,
        val compactVerifiedEvents: Boolean = false,
        val creativeSamples: List<CreativeSample> = emptyList(),
        val verifiedImpacts: Map<String, Long> = emptyMap(),
        val mode: AutoMontageMode = AutoMontageMode.NORMAL
    )

    fun plan(pts: LongArray, events: List<Event>, context: Context = Context(),
             check: () -> Unit = {}): List<MontageSpan> {
        require(pts.size >= 2 && pts[0] == 0L)
        val end = pts.last()
        require(end <= Long.MAX_VALUE - 4 * H)
        for (i in 1..pts.lastIndex) {
            if (i % 4096 == 0) check()
            require(pts[i] > pts[i - 1]) { "Invalid presentation index" }
        }
        require(events.map { it.id }.toSet().size == events.size)
        require(context.alive.all { it.first >= 0 && it.last <= end && it.first < it.last })
        require(context.partitions.all { it in 1 until end && pts.binarySearch(it) >= 0 })
        require(context.cues.all { it in 0 until end })
        context.ownedPovRanges?.let { owned ->
            var previousEnd = -1L
            for (range in owned) {
                require(range.start > previousEnd && range.endExclusive > range.start &&
                    pts.binarySearch(range.start) >= 0 && pts.binarySearch(range.endExclusive) >= 0)
                previousEnd = range.endExclusive
            }
            require(context.locks.all { lock ->
                owned.ownedAt(lock.start)?.let { lock.end <= it.endExclusive } == true
            })
        }
        var priorEligible = false
        val guards = events.mapIndexed { i, e ->
            check()
            val last = e.last ?: e.change
            require(e.id.isNotBlank() && e.prior in 0 until e.change && last in e.change until end)
            require(e.protectStart in 0..e.prior && e.protectEnd in (last + 1)..end)
            val prev = events.getOrNull(i - 1)
            require(prev == null || prev.change <= e.change)
            val hull = context.alive.firstOrNull { e.change in it }
            val eligible = !e.review && hull != null && e.id !in context.dead && e.change - e.prior <= H
            val compact = context.compactVerifiedEvents && !e.review
            var start = if (compact) e.prior - 2 * H else e.change - 4 * H
            if (eligible) {
                start = e.prior - 9_000_000
                val cap = e.change - 3 * H
                val cue = context.cues.filter { it in maxOf(cap, hull.first) until start }.minOrNull()
                if (cue != null) start = maxOf(cap, cue - H / 4)
                if (priorEligible && prev != null && prev.change >= hull.first &&
                    e.change - prev.change <= 4 * H && i - 1 !in context.barriers &&
                    context.partitions.none { it > prev.change && it <= e.change }) {
                    start = minOf(start, prev.change)
                }
            }
            priorEligible = eligible
            val tail = e.change + when {
                eligible -> H
                compact -> 5 * H / 4
                else -> 2 * H
            }
            val impact = context.verifiedImpacts[e.id]
            val requested = if (!e.review && context.creativeSamples.isNotEmpty()) {
                ReplayCreative.context(e, impact, context.creativeSamples, context.mode)
            } else Window(start, tail)
            val guard = Window(minOf(maxOf(0, requested.start), e.protectStart),
                maxOf(minOf(end, requested.end), e.protectEnd))
            if (context.ownedPovRanges == null) guard else {
                val owned = requireNotNull(context.ownedPovRanges.ownedAt(e.protectStart))
                require(e.protectEnd <= owned.endExclusive)
                Window(maxOf(guard.start, owned.start), minOf(guard.end, owned.endExclusive))
            }
        }
        val ranges = (guards + context.locks).sortedWith(compareBy(Window::start, Window::end))
        val blocks = mutableListOf<Window>()
        for (range in ranges) {
            require(range.start >= 0 && range.end <= end && range.start < range.end)
            require(context.partitions.none { it > range.start && it < range.end }) { "Partition conflict" }
            val lo = pts.binarySearch(range.start).let { pts[if (it >= 0) it else -it - 2] }
            val hi = pts.binarySearch(range.end).let { pts[if (it >= 0) it else -it - 1] }
            val edge = blocks.lastOrNull()
            // Reference lexicographic optimum: omit a positive gap, cohabit overlap or
            // touching guards unless a verified partition divides touching frames.
            if (edge == null || edge.end < lo || (edge.end == lo && lo in context.partitions)) {
                blocks += Window(lo, hi)
            } else {
                blocks[blocks.lastIndex] = Window(edge.start, maxOf(edge.end, hi))
            }
        }
        // Independent half-open frame intersection oracle.
        var cursor = 0
        var live = -1L
        var block = -1
        var kept = false
        for (i in 0 until pts.lastIndex) {
            if (i % 4096 == 0) check()
            val a = pts[i]
            val b = pts[i + 1]
            while (cursor < ranges.size && ranges[cursor].start < b) live = maxOf(live, ranges[cursor++].end)
            val include = live > a
            if (kept && (!include || a in context.partitions)) require(blocks[block].end == a)
            if (include && (!kept || a in context.partitions)) require(blocks[++block].start == a)
            kept = include
        }
        require(block + 1 == blocks.size && (!kept || blocks[block].end == end))
        var event = 0
        val spans = blocks.map { w ->
            val ids = mutableListOf<String>()
            while (event < events.size && events[event].change < w.end) {
                val e = events[event++]
                require(w.start <= e.protectStart && e.protectEnd <= w.end)
                ids += e.id
            }
            MontageSpan(w.start, w.end, ids)
        }
        require(event == events.size)
        return spans
    }

    fun fromScan(assetId: String, expectedSource: String, evidenceHash: String,
                 scan: ReplayEvidence, revision: Long, review: ScanReviewDecision? = null,
                 mode: AutoMontageMode = AutoMontageMode.NORMAL, impacts: List<SniperImpact> = emptyList(),
                 checkpoint: () -> Unit = {}): MontagePlan {
        require(assetId.isNotBlank() && expectedSource.matches(sha) && expectedSource == scan.sourceSha256)
        require(evidenceHash.matches(sha) && revision > 0 && scan.modelSha256 == MODEL)
        require(scan.schema == "ghost.replay/1" && scan.clockHz == H.toInt() && scan.ptsTimeBase == "1/1000000")
        require(scan.authority == "review_only" && scan.adaptiveEnabled && scan.baseline.isNotEmpty())
        require((scan.povRegion == null) == (scan.ownedPovRanges == null)) {
            "Reanalyze the locked recording for complete player POV coverage."
        }
        if (review == null) require(scan.issues.isEmpty()) { "Scanner review is required for this legacy plan." }
        val reviewed = review?.let { ScanReview.inspect(scan).retained(it).associateBy { event -> event.id } }
        val pts = LongArray(scan.framePtsUs.size + 1) { i ->
            Math.multiplyExact(scan.framePtsUs.getOrElse(i) { scan.durationUs }, 6L)
        }
        val end = pts.last()
        val events = scan.candidates.mapIndexedNotNull { i, c ->
            require(c.id == "$expectedSource:${i + 1}" && c.supportFrames > 0)
            require(c.status in setOf("kill_candidate", "gap_review", "multi_kill_review",
                "counter_reversal", "adaptive_recovery_review", "unverified_transition") && c.reviewRequired == (c.status != "kill_candidate"))
            val last = c.lastSupportTick ?: c.firstChangedTick
            val at = pts.binarySearch(last)
            require(at in 0 until pts.lastIndex && pts.binarySearch(c.previousReadTick) >= 0 &&
                pts.binarySearch(c.firstChangedTick) >= 0)
            require(c.protectStartTick == maxOf(0, c.previousReadTick - 6) &&
                c.protectEndExclusiveTick == Math.addExact(pts[at + 1], 6L))
            if (scan.ownedPovRanges != null) {
                val owned = scan.ownedPovRanges.ownedAt(c.protectStartTick) ?: return@mapIndexedNotNull null
                if (minOf(end, c.protectEndExclusiveTick) > owned.endExclusive ||
                    owned.endExclusive - owned.start < 600_000L) return@mapIndexedNotNull null
            }
            val retained = if (reviewed == null) c else reviewed[c.id] ?: return@mapIndexedNotNull null
            Event(c.id, c.previousReadTick, c.firstChangedTick, c.lastSupportTick,
                retained.reviewRequired, c.protectStartTick, minOf(end, c.protectEndExclusiveTick))
        }
        // No live qualified life hulls. Never infer them from HUD presence.
        val compact = scan.qualificationVersion == 1
        val contextual = scan.creativeSamples.isNotEmpty()
        val spans = plan(pts, events, Context(ownedPovRanges = scan.ownedPovRanges,
            compactVerifiedEvents = compact, creativeSamples = scan.creativeSamples,
            verifiedImpacts = impacts.associate { it.eventId to minOf(it.beatTick, it.sourceTick - it.uncertaintyTicks) },
            mode = mode), checkpoint)
        val grades = if (contextual) {
            val footage = spans.map { ReplayCreative.inRange(scan.creativeSamples, it.start, it.endExclusive) }
            val reference = ReplayCreative.grade(footage.flatten(), mode)
            footage.map { ReplayCreative.grade(it, mode, reference) }
        } else emptyList()
        val retained = events.map { it.id }.toHashSet()
        return MontagePlan(assetId, expectedSource, evidenceHash, MODEL, end, revision,
            scan.candidates.filter { it.id in retained }.map { reviewed?.getValue(it.id) ?: it }, spans,
            policy = when {
                contextual -> CONTEXTUAL_POLICY
                compact -> QUALIFIED_POLICY
                else -> "editnet/52.4.2"
            }, ownedPovRanges = scan.ownedPovRanges, scanReview = review, grades = grades)
    }

    private fun validate(plan: MontagePlan) {
        require(plan.spans.isNotEmpty()) { "No validated highlights for this recording" }
        require(plan.policy in setOf("editnet/52.4.2", QUALIFIED_POLICY, CONTEXTUAL_POLICY) && plan.clockHz == H.toInt() &&
            plan.sourceSha256.matches(sha) && plan.evidenceSha256.matches(sha) && plan.modelSha256 == MODEL)
        require(if (plan.policy == CONTEXTUAL_POLICY) plan.grades.size == plan.spans.size else plan.grades.isEmpty())
        require(plan.candidates.map { it.id }.distinct().size == plan.candidates.size)
        require(plan.spans.flatMap { it.eventIds } == plan.candidates.map { it.id })
        var end = 0L
        val byId = plan.candidates.associateBy { it.id }
        for (s in plan.spans) {
            require(s.start >= end && s.endExclusive <= plan.sourceEnd && s.endExclusive - s.start >= 600_000L)
            require(s.start % 6 == 0L && s.endExclusive % 6 == 0L && s.eventIds.isNotEmpty())
            require(plan.ownedPovRanges == null ||
                plan.ownedPovRanges.ownedAt(s.start)?.let { s.endExclusive <= it.endExclusive } == true)
            for (id in s.eventIds) {
                val c = byId.getValue(id)
                require(s.start <= c.protectStartTick && s.endExclusive >= minOf(plan.sourceEnd, c.protectEndExclusiveTick))
            }
            end = s.endExclusive
        }
    }

    fun assemble(draft: ProjectDocument, plan: MontagePlan): ProjectDocument {
        validate(plan)
        val source = draft.assets.single { it.kind == MediaAssetKind.VIDEO }
        require(source.id == plan.assetId && !source.isMissing && plan.revision == draft.revision + 1)
        var cursor = 0L
        val clips = plan.spans.mapIndexed { index, s ->
            pinnedClip(plan, index, s, cursor).also { cursor = it.timelineEndUs }
        }
        val music = draft.assets.singleOrNull { it.id == draft.autoConfig.musicAssetId && it.kind == MediaAssetKind.AUDIO }
        val audio = music?.let {
            require(!it.isMissing && it.durationUs >= 100_000)
            listOf(AudioClip(assetId = it.id, label = it.displayName, sourceEndUs = minOf(cursor, it.durationUs)))
        }.orEmpty()
        return draft.copy(videoClips = clips, audioClips = audio, revision = plan.revision,
            autoConfig = draft.autoConfig.copy(targetDurationUs = cursor), montagePlan = plan, sniperSync = null, gemmaSelection = null, sniperMusicPeaks = null,
            sniperVisualImpacts = emptyList(), montageEncodingRevision = null, gemmaCreativePlan = null,
            updatedAtMs = System.currentTimeMillis())
    }

    private fun pinnedClip(plan: MontagePlan, index: Int, span: MontageSpan, cursor: Long) =
        VideoClip(id = "ghost-${plan.revision}-$index", assetId = plan.assetId, timelineStartUs = cursor,
            sourceStartUs = span.start / 6, sourceEndUs = span.endExclusive / 6,
            colorGrade = plan.grades.getOrElse(index) { ColorGradeSettings() })

    fun verifyTimeline(doc: ProjectDocument, expected: MontagePlan) {
        val saved = requireNotNull(doc.montagePlan)
        require(saved == expected) { "Evidence or montage revision changed." }
        validate(saved)
        require(doc.pinnedMontageRevision == saved.revision && !doc.hasMissingAssets)
        require(doc.videoClips.size == saved.spans.size)
        var time = 0L
        doc.videoClips.forEachIndexed { i, clip ->
            val s = saved.spans[i]
            require(clip == pinnedClip(saved, i, s, time))
            time = clip.timelineEndUs
        }
        require(time == doc.totalDurationUs && doc.textOverlays.isEmpty() && doc.imageOverlays.isEmpty())
        val music = doc.autoConfig.musicAssetId
        if (music == null) require(doc.audioClips.isEmpty()) else {
            val a = doc.assets.single { it.id == music && it.kind == MediaAssetKind.AUDIO }
            val clip = requireNotNull(doc.audioClips.singleOrNull()) { "Music track changed" }
            require(clip == AudioClip(id = clip.id, assetId = a.id, label = a.displayName,
                sourceEndUs = minOf(time, a.durationUs)))
        }
    }
}
