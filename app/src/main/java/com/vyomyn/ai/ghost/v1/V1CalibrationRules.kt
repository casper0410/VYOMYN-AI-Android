package com.vyomyn.ai.ghost.v1

/** Three explicitly selected moments, not three adjacent decoded frames. */
internal object V1CalibrationRules {
    const val SAMPLES=3
    const val MIN_GAP_US=1_000_000L
    fun newMoment(previous:List<Long>,timeUs:Long):Boolean =
        timeUs>=0 && previous.all { kotlin.math.abs(it-timeUs)>=MIN_GAP_US }
    fun newCount(previous:List<Int>,count:Int):Boolean = count in 0..99 && count !in previous
    fun uniqueMatch(hits:IntArray):Int? {
        val best=hits.maxOrNull()?:return null
        if(best<3) return null
        return hits.indices.filter { hits[it]==best }.singleOrNull()
    }
    fun complete(times:List<Long>,counts:List<Int>?=null):Boolean =
        times.size==SAMPLES && times.indices.all { newMoment(times.take(it),times[it]) } &&
            (counts==null || counts.size==SAMPLES && counts.indices.all { newCount(counts.take(it),counts[it]) })
}
