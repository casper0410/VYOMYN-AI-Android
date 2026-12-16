package com.vyomyn.ai.ghost.v1

/** T13 candidate envelope from the approved migration contract (60 Hz).
 * A caller must supply confirmed kill frames AND their protected output-frame ranges.
 * This is an opt-in qualification component, not a shipping creative decision.
 */
internal class V1T13 private constructor(val totalFrames: Long) {
    val startFrame: Long get() = totalFrames - FRAME_COUNT

    fun gain(frame: Long): Double {
        require(frame in 0 until totalFrames)
        if (frame <= startFrame) return 1.0
        val t = (frame - startFrame).toDouble() / (FRAME_COUNT - 1)
        return (1.0 - t) * (1.0 - t) * (1.0 + 2.0 * t)
    }

    companion object {
        const val FRAME_COUNT = 18L
        const val MIN_KILL_GAP = 30L

        fun eligible(totalFrames: Long, killFrames: List<Long>, protectedFrames: List<LongRange>): V1T13? {
            require(totalFrames > 0)
            require(killFrames.all { it in 0 until totalFrames })
            require(protectedFrames.all { !it.isEmpty() && it.first >= 0 && it.last < totalFrames })
            if (killFrames.isEmpty() || protectedFrames.isEmpty() ||
                killFrames.any { k -> protectedFrames.none { k in it } }) return null
            if (totalFrames < FRAME_COUNT) return null
            val start = totalFrames - FRAME_COUNT
            if (killFrames.any { start - it < MIN_KILL_GAP } ||
                protectedFrames.any { it.last >= start }) return null
            return V1T13(totalFrames)
        }
    }
}
