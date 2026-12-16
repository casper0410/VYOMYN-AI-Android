package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.v1.V1HudPlacement
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

class V1DualHudProbeTest {
    @Test fun suppliedStripPairsClassifyWithHeldOutContext() {
        val supplied = System.getProperty("ghost.v1.handover")
        assumeNotNull(supplied)
        val directory = File(checkNotNull(supplied), "hud")
        val samples = File(directory, "manifest.csv").readLines().drop(1).filter { it.isNotBlank() }.map { line ->
            val parts = line.split(',')
            Sample(parts[0], V1HudPlacement.valueOf(parts[5]), V1HudPlacement.entries.associateWith { layout ->
                val image = ImageIO.read(File(directory, "strips/${parts[0]}_$layout.png"))
                assertEquals(V1DualHudProbe.WIDTH, image.width)
                assertEquals(V1DualHudProbe.HEIGHT, image.height)
                val rgb = ByteArray(image.width * image.height * 3)
                for (y in 0 until image.height) for (x in 0 until image.width) {
                    val color = image.getRGB(x, y)
                    val offset = (y * image.width + x) * 3
                    rgb[offset] = (color shr 16).toByte()
                    rgb[offset + 1] = (color shr 8).toByte()
                    rgb[offset + 2] = color.toByte()
                }
                rgb
            })
        }
        assertEquals(12, samples.size)
        for (held in samples) {
            val references = samples.filter { it.id != held.id }.groupBy(Sample::placement) { it.strips.getValue(it.placement) }
            val probe = V1DualHudProbe(references)
            assertEquals(held.id, held.placement, probe.classify(
                held.strips.getValue(V1HudPlacement.P1), held.strips.getValue(V1HudPlacement.P2)).placement)
            val blank = ByteArray(500 * 43 * 3)
            assertTrue(probe.classify(blank, blank).valid.isEmpty())
            val p1 = samples.first { it.placement == V1HudPlacement.P1 }.strips.getValue(V1HudPlacement.P1)
            val p2 = samples.first { it.placement == V1HudPlacement.P2 }.strips.getValue(V1HudPlacement.P2)
            assertTrue(probe.classify(p1, p2).ambiguous)
        }
    }

    private data class Sample(val id: String, val placement: V1HudPlacement, val strips: Map<V1HudPlacement, ByteArray>)
}
