package com.vyomyn.ai.ghost.v1

import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round

internal data class V1RichColorParameters(val exposure: Double, val contrast: Double)

/** The handover's RGB8 reference in Kotlin. Production shaders must match it before activation. */
internal object V1RichColors {
    private val weights = doubleArrayOf(.2126, .7152, .0722)
    private fun luma(r: Double, g: Double, b: Double) = weights[0] * r + weights[1] * g + weights[2] * b
    private fun smoothstep(a: Double, b: Double, value: Double): Double {
        val t = ((value - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    fun parameters(rgb: ByteArray, width: Int, height: Int): V1RichColorParameters {
        require(width > 0 && height > 0 && rgb.size.toLong() == width.toLong() * height * 3)
        val luma = DoubleArray(48 * 90)
        var index = 0
        fun pixel(x: Int, y: Int): Double {
            val at = (y * width + x) * 3
            return luma((rgb[at].toInt() and 255) / 255.0, (rgb[at+1].toInt() and 255) / 255.0,
                (rgb[at+2].toInt() and 255) / 255.0)
        }
        for (y in 3 until 51) for (x in 3 until 93) {
            val sx = ((x + .5) * width / 96 - .5).coerceIn(0.0, width - 1.0)
            val sy = ((y + .5) * height / 54 - .5).coerceIn(0.0, height - 1.0)
            val x0 = sx.toInt()
            val y0 = sy.toInt()
            val x1 = minOf(x0 + 1, width - 1)
            val y1 = minOf(y0 + 1, height - 1)
            val top = pixel(x0, y0) * (1 - sx + x0) + pixel(x1, y0) * (sx - x0)
            val bottom = pixel(x0, y1) * (1 - sx + x0) + pixel(x1, y1) * (sx - x0)
            luma[index++] = top * (1 - sy + y0) + bottom * (sy - y0)
        }
        luma.sort()
        fun percentile(fraction: Double): Double {
            val x = (luma.size - 1) * fraction
            val lo = floor(x).toInt()
            return luma[lo] + (luma[minOf(lo + 1, luma.lastIndex)] - luma[lo]) * (x - lo)
        }
        val lo = percentile(.10)
        val mid = percentile(.50)
        val hi = percentile(.95)
        val exposure = (log2(.43 / maxOf(mid, .07)) * .32).coerceIn(-.22, .26)
        return V1RichColorParameters(if (hi > .90) minOf(exposure, maxOf(-.12, (.98 - hi) * .5)) else exposure,
            1.10 * (1 + (.65 - (hi - lo)) * .19).coerceIn(.94, 1.10))
    }

    fun grade(rgb: ByteArray, width: Int, height: Int, parameters: V1RichColorParameters = parameters(rgb, width, height)): ByteArray {
        require(width > 0 && height > 0 && rgb.size.toLong() == width.toLong() * height * 3)
        val result = ByteArray(rgb.size)
        val scale = 2.0.pow(parameters.exposure)
        val decode = DoubleArray(256) { i ->
            val v = i / 255.0
            (if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)) * scale
        }
        fun encode(original: Int, linear: Double): Byte {
            val value = linear.coerceIn(0.0, 1.0)
            val graded = if (value <= .0031308) value * 12.92 else 1.055 * value.pow(1 / 2.4) - .055
            return round(.35 * original + .65 * graded * 255).toInt().coerceIn(0, 255).toByte()
        }
        for (at in rgb.indices step 3) {
            val r = rgb[at].toInt() and 255
            val g = rgb[at+1].toInt() and 255
            val b = rgb[at+2].toInt() and 255
            var cr = decode[r]
            var cg = decode[g]
            var cb = decode[b]
            val y = luma(cr, cg, cb)
            val yc = y.pow(1 / 2.2)
            var goal = (.42 + (yc - .42) * parameters.contrast).coerceIn(0.0, 1.0)
            val highlights = smoothstep(.72, 1.0, yc) * .65
            goal = goal * (1 - highlights) + yc * highlights
            val shadows = (1 - smoothstep(.02, .16, yc)) * .45
            goal = goal * (1 - shadows) + yc * shadows
            goal = .95 * goal + .05 * goal * goal * (3 - 2 * goal)
            val gain = goal.pow(2.2) / maxOf(y, .0001)
            cr *= gain
            cg *= gain
            cb *= gain
            val lum = luma(cr, cg, cb)
            val high = maxOf(cr, cg, cb)
            val vivid = (high - minOf(cr, cg, cb)) / maxOf(high, .001)
            val sat = 1.18 - .18 * smoothstep(.65, 1.0, vivid) * .60
            cr = (lum + (cr - lum) * sat) * 1.005
            cg = lum + (cg - lum) * sat
            cb = (lum + (cb - lum) * sat) * .995
            val anchor = luma(cr, cg, cb).coerceIn(0.0, 1.0)
            val maximum = maxOf(cr, cg, cb)
            val ratio = if (maximum > 1) (1 - anchor) / maxOf(maximum - anchor, 1e-6) else 1.0
            result[at] = encode(r, anchor + (cr - anchor) * ratio)
            result[at+1] = encode(g, anchor + (cg - anchor) * ratio)
            result[at+2] = encode(b, anchor + (cb - anchor) * ratio)
        }
        return result
    }
}
