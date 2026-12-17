package com.vyomyn.ai.ghost.v1

import kotlinx.serialization.Serializable

@Serializable
internal enum class V1HudPlacement { P1, P2 }
@Serializable
internal enum class V1ReadStatus { ACCEPTED, POV_REJECTED, HUD_AMBIGUOUS, HUD_ABSENT, LOW_MARGIN }

@Serializable
internal data class V1CounterRead(val ptsUs: Long, val status: V1ReadStatus, val placement: V1HudPlacement? = null,
                                  val value: Int? = null, val confidence: Double? = null) {
    init {
        require(ptsUs >= 0)
        if (status == V1ReadStatus.ACCEPTED) {
            require(placement != null && value != null && value in 0..99 &&
                confidence != null && confidence.isFinite() && confidence >= 1.0)
        } else require(value == null)
    }
}

@Serializable
internal data class V1CounterTransition(val before: V1CounterRead, val after: V1CounterRead, val lastSupportUs: Long) {
    val switched get() = before.placement != after.placement
}

/** Recovered dense rule. Results depend on qualified input and do not upgrade scanner authority. */
internal object V1CounterEvidence {
    private data class Run(val first: V1CounterRead, val last: V1CounterRead, val count: Int)

    fun windows(coarse: List<V1CounterRead>, durationUs: Long): List<LongRange> {
        require(coarse.zipWithNext().all { (a, b) -> a.ptsUs < b.ptsUs })
        val result = mutableListOf<LongRange>()
        for ((a, b) in coarse.filter { it.status == V1ReadStatus.ACCEPTED }.zipWithNext()) {
            if (b.value != a.value!! + 1 || b.ptsUs - a.ptsUs > 1_000_000L) continue
            val start = (a.ptsUs - 350_000).coerceAtLeast(0)
            val end = (b.ptsUs + 350_000).coerceAtMost(durationUs)
            val last = result.lastOrNull()
            if (last != null && start <= last.last) result[result.lastIndex] = last.first..maxOf(last.last, end)
            else result += start..end
        }
        return result
    }

    /** Recover possible rapid consecutive changes without changing pinned reference windows.
     * A jump requests dense inspection, never synthetic intervening kills. */
    fun adaptiveWindows(coarse: List<V1CounterRead>,durationUs: Long): List<LongRange> {
        require(coarse.zipWithNext().all { (a,b) -> a.ptsUs<b.ptsUs })
        val ranges=mutableListOf<LongRange>()
        for((a,b) in coarse.filter { it.status==V1ReadStatus.ACCEPTED }.zipWithNext()) {
            if(b.value==a.value) continue
            val from=(a.ptsUs-350_000).coerceAtLeast(0)
            val to=(b.ptsUs+350_000).coerceAtMost(durationUs)
            val prior=ranges.lastOrNull()
            if(prior!=null && from<=prior.last) ranges[ranges.lastIndex]=prior.first..maxOf(prior.last,to)
            else ranges+=from..to
        }
        return ranges
    }

    fun reconcile(dense: List<V1CounterRead>, barriers: List<V1CounterRead> = emptyList()): List<V1CounterTransition> {
        require(dense.zipWithNext().all { (a, b) -> a.ptsUs < b.ptsUs })
        val blocked = (dense.asSequence() + barriers.asSequence()).filter {
            it.status in setOf(V1ReadStatus.POV_REJECTED, V1ReadStatus.HUD_AMBIGUOUS)
        }.map(V1CounterRead::ptsUs).distinct().sorted().toList().toLongArray()
        fun clear(a: Long, b: Long): Boolean {
            val at = blocked.binarySearch(a).let { if (it < 0) -it - 1 else it }
            return at == blocked.size || blocked[at] > b
        }
        val runs = mutableListOf<Run>()
        for (read in dense) {
            if (read.status != V1ReadStatus.ACCEPTED) continue
            val prior = runs.lastOrNull()
            if (prior != null && prior.last.placement == read.placement && prior.last.value == read.value &&
                read.ptsUs - prior.last.ptsUs <= 100_000 && clear(prior.last.ptsUs, read.ptsUs)) {
                runs[runs.lastIndex] = Run(prior.first, read, prior.count + 1)
            } else runs += Run(read, read, 1)
        }
        return runs.zipWithNext().mapNotNull { (old, next) ->
            if (old.count < 3 || next.count < 3 || next.first.value != old.last.value!! + 1) return@mapNotNull null
            val maxGap = if (old.last.placement == next.first.placement) 100_000L else 750_000L
            if (next.first.ptsUs - old.last.ptsUs > maxGap || !clear(old.last.ptsUs, next.first.ptsUs)) return@mapNotNull null
            V1CounterTransition(old.last, next.first, next.last.ptsUs)
        }
    }
}
