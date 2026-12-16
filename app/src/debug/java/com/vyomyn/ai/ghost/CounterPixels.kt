package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.v1.CounterNetV3Contract
import com.vyomyn.ai.ghost.v1.HudGuardPort
import com.vyomyn.ai.ghost.v1.HudRead
import java.nio.ByteBuffer
import kotlin.math.sqrt

internal const val RGB_SIZE = CounterNetV3Contract.RGB_BYTES
internal const val HUD_THRESHOLD = 5.323213815689087

internal class CounterPixels : HudGuardPort {
    private val centre = FloatArray(1550)
    private val sides = FloatArray(1240)
    private val sums = FloatArray(8)
    private val gray = IntArray(4300)
    private val means = FloatArray(3)
    private val deviations = FloatArray(3)
    private val scaled = FloatArray(RGB_SIZE)

    fun normalize(rgb: ByteArray, buffer: ByteBuffer) {
        require(rgb.size == RGB_SIZE)
        means.fill(0f)
        deviations.fill(0f)
        for (i in rgb.indices) {
            val x = (rgb[i].toInt() and 255) / 255f
            scaled[i] = x
            means[i % 3] += x
        }
        for (c in 0..2) means[c] /= 4300f
        for (i in scaled.indices) {
            val d = scaled[i] - means[i % 3]
            scaled[i] = d
            deviations[i % 3] += d * d
        }
        for (c in 0..2) deviations[c] = sqrt(deviations[c] / 4300f).coerceAtLeast(CounterNetV3Contract.STD_FLOOR)
        buffer.clear()
        for (i in scaled.indices) buffer.putFloat(scaled[i] / deviations[i % 3])
        buffer.flip()
    }

    override fun observe(rgb: ByteArray): HudRead {
        val value = ratio(rgb)
        return HudRead(value, value > HUD_THRESHOLD)
    }

    /** OpenCV RGB2GRAY on uint8, 3x3 Sobel with REFLECT_101 at the side edges. */
    fun ratio(rgb: ByteArray): Float {
        require(rgb.size == RGB_SIZE)
        for (p in gray.indices) {
            val i = p * 3
            val r = rgb[i].toInt() and 255
            val g = rgb[i + 1].toInt() and 255
            val b = rgb[i + 2].toInt() and 255
            gray[p] = (9798 * r + 19235 * g + 3735 * b + 16384) shr 15
        }
        var c = 0
        var s = 0
        for (y in 6..36) for (x in 0..99) {
            if (x in 20..24 || x in 75..79) continue
            val m = y * 100 + x
            val l = if (x == 0) m + 1 else m - 1
            val r = if (x == 99) m - 1 else m + 1
            val gx = gray[r-100] - gray[l-100] + 2 * (gray[r] - gray[l]) + gray[r+100] - gray[l+100]
            val gy = gray[l+100] - gray[l-100] + 2 * (gray[m+100] - gray[m-100]) + gray[r+100] - gray[r-100]
            val magnitude = sqrt((gx * gx + gy * gy).toFloat())
            if (x in 25..74) centre[c++] = magnitude else sides[s++] = magnitude
        }
        return (sum(centre) / centre.size) / (sum(sides) / sides.size + .1f)
    }

    // Match NumPy float32 pairwise reductions, including the final partial block.
    private fun sum(values: FloatArray, start: Int = 0, size: Int = values.size): Float {
        if (size > 128) {
            val left = size / 16 * 8
            return sum(values, start, left) + sum(values, start + left, size - left)
        }
        sums.fill(0f)
        val stop = size / 8 * 8
        for (i in 0 until stop) sums[i % 8] += values[start + i]
        var result = ((sums[0] + sums[1]) + (sums[2] + sums[3])) +
            ((sums[4] + sums[5]) + (sums[6] + sums[7]))
        for (i in stop until size) result += values[start + i]
        return result
    }
}
