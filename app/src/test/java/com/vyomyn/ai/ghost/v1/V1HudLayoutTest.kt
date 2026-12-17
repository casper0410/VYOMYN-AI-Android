package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.HudRegion
import org.junit.Assert.*
import org.junit.Test

class V1HudLayoutTest {
    @Test fun strictLayoutAndContext() {
        val base=V1HudLayout(2400,1080)
        assertTrue(base.compatible(V1HudLayout(2800,1260)))
        assertFalse(base.compatible(V1HudLayout(1920,1080)))
        assertTrue(runCatching { V1HudLayout(1600,720) }.isFailure)
        val counter=HudRegion(2270.0/2400,985.0/1080,2370.0/2400,1028.0/1080)
        val strip=base.strip(counter)
        assertEquals(500.0,(strip.right-strip.left)*2400,1e-7)
        assertEquals(390.0,(counter.left-strip.left)*2400,1e-7)
        assertTrue(runCatching { base.strip(HudRegion(.01,.90,.05,.94)) }.isFailure)
    }
    @Test fun roughTapAndBoxAreAlignedWithoutPreciseCoordinates() {
        for(layout in listOf(V1HudLayout(2400,1080),V1HudLayout(2800,1260),V1HudLayout(1920,1080))) {
            val tap=V1HudAlignment.hint(layout,.966,.931)
            val options=V1HudAlignment.candidates(layout,tap)
            assertTrue(options.isNotEmpty() && options.size<=248)
            assertEquals(.96665,(options.first().left+options.first().right)/2,1e-6)
            val rough=HudRegion(.959,.919,.972,.943)
            assertEquals(options.first(),V1HudAlignment.candidates(layout,rough).first())
            val alternate=V1HudAlignment.candidates(layout,V1HudAlignment.hint(layout,.85,.84))
            assertTrue(alternate.isNotEmpty())
            assertEquals(.85,(alternate.first().left+alternate.first().right)/2,1e-6)
            (options+alternate).forEach { layout.strip(it) }
            assertTrue(V1HudAlignment.candidates(layout,V1HudAlignment.hint(layout,.02,.5)).isEmpty())
            assertFalse(V1HudAlignment.distinct(options.first(),options.first()))
            assertTrue(V1HudAlignment.distinct(options.first(),alternate.first()))
        }
    }
    @Test fun coverageNeverBridgesUnknownOrMissingFrames() {
        val coverage=V1OwnedCoverage()
        listOf(0L to true,10_000L to true,20_000L to false,30_000L to true,
            40_000L to true,200_000L to true,210_000L to true).forEach { (p,o) -> coverage.observe(p,o) }
        val ranges=coverage.finish()
        assertEquals(listOf(0L to 120_000L,180_000L to 240_000L,1_200_000L to 1_260_000L),
            ranges.map { it.start to it.endExclusive })
    }
}
