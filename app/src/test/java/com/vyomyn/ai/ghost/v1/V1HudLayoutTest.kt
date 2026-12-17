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
        for(layout in listOf(V1HudLayout(2400,1080),V1HudLayout(2800,1260),V1HudLayout(1920,1080),V1HudLayout(3840,2160),V1HudLayout(4800,2160))) {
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
    @Test fun nameLocalizationScalesAndExcludesCounterAndIcon() {
        for(layout in listOf(V1HudLayout(2400,1080),V1HudLayout(2800,1260),V1HudLayout(3840,2160),V1HudLayout(4800,2160))) {
            val counter=V1HudAlignment.candidates(layout,V1HudAlignment.hint(layout,.966,.931)).first()
            val strip=layout.strip(counter)
            val zone=V1NameAlignment.zone(layout,counter)
            val frames=List(4) { frame ->
                ByteArray(500*43*3).also { rgb ->
                    for(y in 0 until 43) for(x in 0 until 500) {
                        val i=(y*500+x)*3
                        rgb[i]=200.toByte();rgb[i+1]=170.toByte();rgb[i+2]=(20+frame*3).toByte()
                        // Synthetic letter-like vertical strokes, plus a distant icon and number.
                        if(y in 13..29 && ((x in 65..190 && (x-65)%11 in 0..3) || x in 330..350 || x in 433..444))
                            rgb[i+2]=230.toByte()
                    }
                }
            }
            val tap=V1NameAlignment.hint(layout,counter,strip.left+(strip.right-strip.left)*.26,(zone.top+zone.bottom)/2)
            val found=requireNotNull(V1NameAlignment.locate(layout,counter,tap,frames))
            assertTrue(found.left<strip.left+(strip.right-strip.left)*65/500)
            assertTrue(found.right>strip.left+(strip.right-strip.left)*187/500)
            assertTrue(found.right<=zone.right && found.right<counter.left)
            assertNull(V1NameAlignment.locate(layout,counter,tap,List(4){ByteArray(500*43*3)}))
            assertNull(V1NameAlignment.locate(layout,counter,tap,frames.take(2)))
        }
        assertTrue(V1HudLayout(1920,1080).compatible(V1HudLayout(3840,2160)))
        assertTrue(V1HudLayout(2400,1080).compatible(V1HudLayout(4800,2160)))
        assertFalse(V1HudLayout(2400,1080).compatible(V1HudLayout(3840,2160)))
    }
    @Test fun independentNamePositionRemainsLocalAndScales() {
        for(layout in listOf(V1HudLayout(2400,1080),V1HudLayout(4800,2160),V1HudLayout(3840,2160))) {
            val counter=V1HudAlignment.candidates(layout,V1HudAlignment.hint(layout,.966,.931)).first()
            val hint=V1NameAlignment.hint(layout,counter,.3,.2)
            val search=V1NameAlignment.search(layout,counter,hint)
            assertEquals(.3,(search.strip.left+search.strip.right)/2,1e-8)
            assertEquals(.2,(search.strip.top+search.strip.bottom)/2,1e-8)
            assertTrue(search.strip.right-search.strip.left<=.40)
            assertEquals(V1NameAlignment.W,search.end)
            val frames=List(4) {
                ByteArray(500*43*3).also { rgb ->
                    for(y in 13..29) for(x in 185..315) if((x-185)%11 in 0..3)
                        rgb[(y*500+x)*3+2]=230.toByte()
                }
            }
            val found=requireNotNull(V1NameAlignment.locate(search,hint,frames))
            assertTrue(found.left<.3 && found.right>.3 && found.right<counter.left)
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
