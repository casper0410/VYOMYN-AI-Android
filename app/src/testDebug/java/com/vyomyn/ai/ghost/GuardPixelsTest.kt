package com.vyomyn.ai.ghost

import org.junit.Test
import org.junit.Assert.*

class GuardPixelsTest {
    @Test fun blankAndRedRing() {
        val pixels = IntArray(2400*1080)
        assertEquals(0,GuardPixels.damage(pixels).pixels)
        val blank = GuardPixels.life(pixels,0,0.0)
        assertEquals(0f,blank.bright,0f)
        assertEquals("unknown",AdvisoryGuards.life(listOf(blank)).first.single())
        for (y in 250..830) for (x in 900..1500) {
            val d = (x-1200)*(x-1200)+(y-540)*(y-540)
            if (d in 265*265..275*275) pixels[y*2400+x] = 0xff0000
        }
        val ring = GuardPixels.damage(pixels)
        assertEquals(360,ring.isolated)
        assertEquals("unknown",ring.evidence("unknown"))
        assertEquals("strong_candidate",ring.evidence("alive"))
        pixels.fill(0xffffff)
        assertEquals(1f,GuardPixels.life(pixels,6,8.0).bright,0f)
        assertEquals(0f,GuardPixels.life(pixels,6,8.0).curve,0f)
    }
}
