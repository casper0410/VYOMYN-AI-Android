package com.vyomyn.ai.ghost.edit

import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.api.ownedAt
import kotlinx.serialization.Serializable

/** A user's choices apply only to the evidence digest on the enclosing montage plan. */
@Serializable
data class ScanReviewDecision(val confirmedIds: List<String> = emptyList(),
                              val diagnosticSubset: List<String>? = null)

internal object ScanReview {
    data class Queue(
        val ready: List<CounterChange>,
        val reviewable: List<CounterChange>,
        val conflicts: List<CounterChange>,
        val transientConflicts: Int
    ) {
        fun retained(decision: ScanReviewDecision): List<CounterChange> {
            val ids = decision.confirmedIds.toSet()
            require(ids.size == decision.confirmedIds.size && ids.all { id -> reviewable.any { it.id == id } }) {
                "Candidate review no longer matches this scan."
            }
            val selected = decision.diagnosticSubset?.let { subset ->
                require(com.vyomyn.ai.BuildConfig.DEVICE_DIAGNOSTICS && subset.isNotEmpty() &&
                    subset.distinct().size == subset.size && subset.all { id -> ready.any { it.id == id } })
                ready.filter { it.id in subset }
            } ?: ready
            return (selected + reviewable.filter { it.id in ids }).sortedBy { it.firstChangedTick }
        }
    }

    fun inspect(scan: ReplayEvidence): Queue {
        val owned = scan.ownedPovRanges
        val sourceEnd = Math.multiplyExact(scan.durationUs, 6L)
        fun withinPov(c: CounterChange) = owned == null ||
            owned.ownedAt(c.protectStartTick)?.let {
                minOf(sourceEnd, c.protectEndExclusiveTick) <= it.endExclusive &&
                    it.endExclusive - it.start >= 600_000L
            } == true
        val eligible = scan.candidates.filter { it.after > it.before && withinPov(it) }
        val conflicts = (scan.issues + scan.candidates.filter { it.after < it.before })
            .filter(::withinPov)
            .distinctBy { Triple(it.before, it.after, it.firstChangedTick) }
            .sortedBy { it.firstChangedTick }
        // An immediate return to the same read in the same dense window is a
        // bounded counter discontinuity. Quarantine its bracket even after dismissal.
        val transient = mutableSetOf<String>()
        for ((a, b) in conflicts.zipWithNext()) {
            if (a !in scan.issues || b !in scan.issues || a.id in transient ||
                a.before != b.after || a.after != b.before ||
                b.firstChangedTick - a.firstChangedTick !in 1..600_000L ||
                a.lastSupportTick != b.previousReadTick) continue
            transient += a.id
            transient += b.id
        }
        val ready = mutableListOf<CounterChange>()
        val reviewable = mutableListOf<CounterChange>()
        for (candidate in eligible) {
            val overlapsConflict = conflicts.any {
                candidate.previousReadTick < (it.lastSupportTick ?: it.firstChangedTick) &&
                    it.previousReadTick < (candidate.lastSupportTick ?: candidate.firstChangedTick)
            }
            if (candidate.reviewRequired || overlapsConflict) {
                reviewable += if (candidate.reviewRequired) candidate else
                    candidate.copy(status = "counter_conflict_review", reviewRequired = true)
            } else ready += candidate
        }
        return Queue(ready, reviewable, conflicts.filterNot { it.id in transient }, transient.size)
    }
}
