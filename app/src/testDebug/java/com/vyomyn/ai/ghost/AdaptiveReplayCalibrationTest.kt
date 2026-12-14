package com.vyomyn.ai.ghost

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.PixelRegion
import com.vyomyn.ai.ghost.api.ReplayHudProfile
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdaptiveReplayCalibrationTest {
    private val first = ReplayHudProfile(1, HudRegion(.25, .25, .75, .75))
    private val second = ReplayHudProfile(2, HudRegion(.1, .1, .2, .3))

    @Test fun normalizedEdgesScaleToDisplayAndRejectInvalidRegions() {
        assertEquals(PixelRegion(50, 25, 150, 75), first.counter.pixels(200, 100))
        assertEquals(PixelRegion(100, 50, 300, 150), first.counter.pixels(400, 200))
        assertThrows(IllegalArgumentException::class.java) { HudRegion(.5, .1, .3, .9) }
        assertThrows(IllegalArgumentException::class.java) { HudRegion(0.0, Double.NaN, .3, .9) }
        assertThrows(IllegalArgumentException::class.java) { ReplayHudProfile(3, first.counter) }
    }

    @Test fun selectedRegionMapsToSamePixelsAtEveryRotation() {
        fun extract(angle: Int): ByteArray {
            val sideways = angle == 90 || angle == 270
            val width = if (sideways) 80 else 200
            val height = if (sideways) 200 else 80
            val y = ByteArray(width * height)
            for (row in 0 until 80) for (col in 0 until 200) {
                val (x, yy) = when (angle) {
                    90 -> row to height - 1 - col
                    180 -> width - 1 - col to height - 1 - row
                    270 -> width - 1 - row to col
                    else -> col to row
                }
                y[yy * width + x] = (16 + (col + 2 * row) % 200).toByte()
            }
            val uv = Plane(ByteBuffer.wrap(ByteArray(width * height / 4) { 128.toByte() }), width / 2, 1)
            return ReplayCrop(width, height, angle, first.counter)
                .extract(Plane(ByteBuffer.wrap(y), width, 1), uv, uv, 0, 0)
        }
        val reference = extract(0)
        assertEquals(RGB_SIZE, reference.size)
        assertTrue(reference.toSet().size > 50)
        for (angle in listOf(90, 180, 270)) assertArrayEquals(reference, extract(angle))
    }

    @Test fun corroboratedCounterReadsTolerateBriefDisappearance() {
        assertEquals(4, support(listOf(8, 8, null, 9, 9, null)))
        assertEquals(0, support(listOf(null, null, 8, null, null)))
        assertEquals(0, support(listOf(8, 8, 18, 8)))
        assertEquals(0, support(listOf(8, 9, 10)))
    }

    @Test fun probesPreferTheMoreReliablePlacementWithStableTies() {
        assertNull(chooseProfile(mapOf(first to listOf(0, 3, 0), second to listOf(0, 0, 0))))
        assertEquals(second, chooseProfile(mapOf(first to listOf(4, 0, 0), second to listOf(0, 3, 3))))
        assertEquals(first, chooseProfile(mapOf(second to listOf(0, 3, 3), first to listOf(3, 0, 3))))
        assertEquals(second, chooseProfile(mapOf(first to listOf(3, 3), second to listOf(4, 4))))
    }

    @Test fun persistenceReplacesOnlyChosenSlotAndResetClearsBoth() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ReplayProfileStore(context)
        store.clear()
        try {
            assertTrue(store.read().isEmpty())
            store.save(first)
            store.save(second)
            assertEquals(listOf(first, second), ReplayProfileStore(context).read())
            val corrected = second.copy(counter = HudRegion(.2, .2, .3, .35))
            store.save(corrected)
            assertEquals(listOf(first, corrected), store.read())
            store.clear()
            assertTrue(ReplayProfileStore(context).read().isEmpty())
        } finally {
            store.clear()
        }
    }
}
