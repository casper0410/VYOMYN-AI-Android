package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.PovRange

/** Ownership at every decoded presentation, never extrapolate through unknown frames,
 * missing timestamp gaps or beyond the final observed boundary. */
internal class V1OwnedCoverage {
    private val ranges=mutableListOf<PovRange>()
    private var start: Long?=null
    private var last=-1L
    private var finished=false
    fun observe(ptsUs: Long,owned: Boolean) {
        check(!finished)
        require(ptsUs>last)
        if(last>=0 && ptsUs-last>100_000) close(last)
        if(owned) { if(start==null) start=ptsUs } else close(ptsUs)
        last=ptsUs
    }
    private fun close(end: Long) {
        start?.let { if(end>it) ranges+=PovRange(V1OutputClock.usToTicks(it),V1OutputClock.usToTicks(end)) }
        start=null
    }
    fun finish(): List<PovRange> {
        check(!finished); finished=true
        close(last)
        return ranges.toList()
    }
}
