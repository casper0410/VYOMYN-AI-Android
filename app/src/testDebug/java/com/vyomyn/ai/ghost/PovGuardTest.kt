package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.api.CounterObservation
import com.vyomyn.ai.ghost.api.PovRange
import org.junit.Assert.*
import org.junit.Test

class PovGuardTest {
    private fun image(other: Boolean = false, shift: Int = 0, blank: Boolean = false): ByteArray {
        val a = ByteArray(PovGuard.W*PovGuard.H*3)
        for (y in 0 until PovGuard.H) for (x in 0 until PovGuard.W) {
            val i = (y*PovGuard.W+x)*3
            val glyph = !blank && y in 9..26 && if(other) (x-shift) in 65..125 && (x-shift)%9<3
                else (x-shift) in 14..56 && (x-shift)%8<3
            a[i] = (if(glyph) 245 else 210).toByte()
            a[i+1] = (if(glyph) 245 else 178).toByte()
            a[i+2] = (if(glyph) 245 else 50).toByte()
        }
        return a
    }
    @Test fun matchingIsConservative() {
        val guard = PovGuard(image())
        assertTrue(guard.matches(image(shift=2)))
        assertFalse(guard.matches(image(other=true)))
        assertFalse(guard.matches(image(blank=true)))
    }
    @Test fun noKillFromForeignOrReturnJump() {
        val pts = LongArray(8) { it*500_000L }
        val counter = CounterTimeline("source",pts,4_000_000L)
        fun row(i:Int,n:Int?,owned:Boolean) = CounterObservation(i,pts[i],ticks(pts[i]),6f,n,null,povOwned=owned)
        val rows = listOf(row(0,4,true),row(1,5,true),row(2,null,false),row(3,null,false),
            row(4,5,true),row(5,6,true),row(6,null,false),row(7,8,true))
        assertEquals(listOf(4 to 5,5 to 6),counter.baseline(rows).map { it.before to it.after })
    }

    @Test fun unsampledSpectatorFrameStillBreaksCounterContinuity() {
        val pts = LongArray(10) { it * 100_000L }
        val owned = listOf(PovRange(0, ticks(pts[3])), PovRange(ticks(pts[4]), ticks(1_000_000L)))
        val counter = CounterTimeline("source", pts, 1_000_000L, owned)
        fun row(i: Int, n: Int) = CounterObservation(i, pts[i], ticks(pts[i]), 6f, n, 0, povOwned = true)
        assertEquals(listOf(4 to 5), counter.baseline(listOf(row(0, 1), row(5, 4), row(9, 5)))
            .map { it.before to it.after })
        assertEquals(2, correct(listOf(row(0, 1), row(5, 2), row(9, 1)), owned)[1].corrected)
    }
}
