package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.PovRange
import kotlinx.serialization.Serializable

/** Independent labels, chosen before scanning. Never inferred from predicted counters. */
@Serializable
internal data class V1ScanTruth(val schema: String,val sourceSha256: String,val mode: String,
    val toleranceUs: Long,val owned: List<V1QualificationRange>,val kills: List<V1QualificationKill>)

internal data class V1ScanScore(val expected: Int,val predicted: Int,val matched: Int,
    val foreignCoverageTicks: Long,val missingKillCoverage: Int,val unresolved: Int) {
    val missed get()=expected-matched
    val falsePositives get()=predicted-matched
    val passes get()=expected>0 && missed==0 && falsePositives==0 &&
        foreignCoverageTicks==0L && missingKillCoverage==0 && unresolved==0
}

internal object V1ScanAccuracy {
    fun evaluate(truth: V1ScanTruth, sourceSha: String,durationUs: Long,
        transitions: List<V1CounterTransition>,coverage: List<PovRange>,unresolved: List<LongRange>): V1ScanScore {
        require(truth.schema=="ghost.v1.scan-truth/1" && sourceSha.matches(sha256Pattern) &&
            truth.sourceSha256==sourceSha && truth.toleranceUs in 0..100_000)
        V1MatchMode.valueOf(truth.mode)
        val end=V1OutputClock.usToTicks(durationUs)
        fun validate(ranges: List<PovRange>) {
            var last=0L
            for(r in ranges) { require(r.start>=last && r.endExclusive>r.start && r.endExclusive<=end); last=r.endExclusive }
        }
        val owned=truth.owned.map { PovRange(it.startTick,it.endExclusiveTick) }
        validate(owned); validate(coverage)
        require(owned.isNotEmpty() && truth.kills.size<=4096 && truth.kills.map { it.id }.distinct().size==truth.kills.size)
        require(truth.kills.zipWithNext().all { (a,b) -> a.tick<b.tick })
        for(k in truth.kills) require(k.id.isNotBlank() && k.protectStart<=k.tick && k.tick<k.protectEndExclusive &&
            owned.any { k.protectStart>=it.start && k.protectEndExclusive<=it.endExclusive })
        val tolerance=truth.toleranceUs*6
        val actual=transitions.map { it.after.ptsUs*6 }.sorted()
        require(actual.all { it in 0 until end })
        var i=0; var j=0; var matched=0
        // Sorted one-to-one interval matching: duplicate predictions cannot earn another match.
        while(i<truth.kills.size && j<actual.size) {
            val delta=actual[j]-truth.kills[i].tick
            when {
                delta < -tolerance -> j++
                delta > tolerance -> i++
                else -> { matched++; i++; j++ }
            }
        }
        val foreign=coverage.sumOf { detected ->
            (detected.endExclusive-detected.start)-owned.sumOf { label ->
                (minOf(detected.endExclusive,label.endExclusive)-maxOf(detected.start,label.start)).coerceAtLeast(0)
            }
        }
        val missing=truth.kills.count { k -> coverage.none { k.protectStart>=it.start && k.protectEndExclusive<=it.endExclusive } }
        // Unknown intervals overlapping labelled kills must not be silently promoted;
        // unowned/blank intervals outside the truth are expected, not automatic failures.
        val unresolvedKills=truth.kills.count { k ->
            unresolved.any { k.tick in it.first*6..it.last*6 }
        }
        return V1ScanScore(truth.kills.size,actual.size,matched,foreign,missing,unresolvedKills)
    }
}
