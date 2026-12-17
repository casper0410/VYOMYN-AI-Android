package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.v1.V1HudPlacement
import kotlin.math.sqrt

/** Crop-level reconstruction only. Calibration banks must be bound to their layout. */
internal class V1DualHudProbe(references: Map<V1HudPlacement, List<ByteArray>>) {
    private val banks = references.mapValues { (_, rows) -> rows.map { context(it) } }
    private val pixels = CounterPixels()

    init { require(banks.isNotEmpty() && banks.keys.all { it in V1HudPlacement.entries } && banks.values.all(List<FloatArray>::isNotEmpty)) }

    data class Read(val placement: V1HudPlacement, val ratio: Float, val center: Double, val context: Double)
    data class Decision(val valid: List<Read>) {
        val placement get() = valid.singleOrNull()?.placement
        val ambiguous get() = valid.size > 1
    }

    fun classify(p1: ByteArray, p2: ByteArray): Decision = Decision(
        listOfNotNull(if(V1HudPlacement.P1 in banks) probe(V1HudPlacement.P1, p1) else null,
            if(V1HudPlacement.P2 in banks) probe(V1HudPlacement.P2, p2) else null)
    )

    fun probe(placement: V1HudPlacement, strip: ByteArray): Read? {
        val counter = field(strip, 390)
        val ratio = pixels.ratio(counter)
        if (ratio <= HUD_THRESHOLD) return null
        val center = counterCenter(counter)
        if (center !in 49.0..55.0) return null
        val feature = context(strip)
        val score = banks.getValue(placement).maxOf { ref ->
            feature.indices.sumOf { feature[it].toDouble() * ref[it] }
        }
        return if (score >= .65) Read(placement, ratio, center, score) else null
    }

    companion object {
        const val WIDTH = 500
        const val HEIGHT = 43

        fun field(strip: ByteArray, x: Int): ByteArray {
            require(strip.size == WIDTH * HEIGHT * 3 && x in 0..WIDTH - 100)
            val output = ByteArray(RGB_SIZE)
            for (y in 0 until HEIGHT) {
                val at = (y * WIDTH + x) * 3
                strip.copyInto(output, y * 300, at, at + 300)
            }
            return output
        }

        fun counterCenter(counter: ByteArray): Double {
            require(counter.size == RGB_SIZE)
            val gradient = gradients(counter)
            var total = 0.0
            var weighted = 0.0
            for (y in 6 until 37) for (x in 20 until 80) {
                val g = gradient[y*100+x]
                total += g
                weighted += g*x
            }
            return weighted / total
        }

        private fun context(strip: ByteArray): FloatArray {
            val g = gradients(field(strip, 290))
            val value = FloatArray(35 * 49) { g[(it / 49 + 4) * 100 + it % 49 + 43] }
            val mean = value.average().toFloat()
            val centered = FloatArray(value.size) { value[it] - mean }
            val norm = sqrt(centered.sumOf { it.toDouble() * it })
            if (norm == 0.0) return centered
            return FloatArray(value.size) { (centered[it] / norm).toFloat() }
        }

        private fun gradients(rgb: ByteArray): FloatArray {
            val gray = IntArray(rgb.size / 3) { pix ->
                val i = pix * 3
                val r = rgb[i].toInt() and 255
                val g = rgb[i+1].toInt() and 255
                val b = rgb[i+2].toInt() and 255
                (9798*r + 19235*g + 3735*b + 16384) shr 15
            }
            fun at(x: Int, y: Int): Int {
                val rx = when (x) { -1 -> 1; 100 -> 98; else -> x }
                val ry = when (y) { -1 -> 1; HEIGHT -> HEIGHT - 2; else -> y }
                return gray[ry * 100 + rx]
            }
            return FloatArray(gray.size) { i ->
                val x = i % 100
                val y = i / 100
                val gx = at(x+1,y-1) - at(x-1,y-1) + 2*(at(x+1,y) - at(x-1,y)) + at(x+1,y+1) - at(x-1,y+1)
                val gy = at(x-1,y+1) - at(x-1,y-1) + 2*(at(x,y+1) - at(x,y-1)) + at(x+1,y+1) - at(x+1,y-1)
                sqrt((gx*gx + gy*gy).toFloat())
            }
        }
    }
}
