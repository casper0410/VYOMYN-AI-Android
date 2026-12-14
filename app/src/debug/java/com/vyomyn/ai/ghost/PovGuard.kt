package com.vyomyn.ai.ghost

import kotlin.math.sqrt

/** Offline identity template from the user's selected name field. No OCR, player
 * training or global identity persistence. A mismatch is unknown/foreign, never a kill. */
internal class PovGuard(rgb: ByteArray) {
    companion object {
        const val W = 160
        const val H = 36
        private const val THRESHOLD = .70
        private fun feature(rgb: ByteArray): DoubleArray {
            require(rgb.size == W * H * 3)
            val output = DoubleArray(W * H)
            fun reflect(p: Int, n: Int) = if (p < 0) -p else if (p >= n) 2*n-p-2 else p
            fun blue(x: Int,y: Int) = (rgb[(reflect(y,H)*W+reflect(x,W))*3+2].toInt() and 255).toDouble()
            // Separable 9x9 local blue-channel mean suppresses the changing yellow panel.
            val horizontal = DoubleArray(W*H)
            for (y in 0 until H) for (x in 0 until W) {
                var sum = 0.0
                for (dx in -4..4) sum += blue(x+dx,y)
                horizontal[y*W+x] = sum/9
            }
            for (y in 3 until H-3) for (x in 3 until W-3) {
                var mean = 0.0
                for (dy in -4..4) mean += horizontal[reflect(y+dy,H)*W+x]
                output[y*W+x] = (blue(x,y)-mean/9).coerceAtLeast(0.0)
            }
            return output
        }
        private fun norm(a: DoubleArray) = sqrt(a.sumOf { it*it })
    }
    private val reference = feature(rgb)
    private val referenceNorm = norm(reference)
    init { require(referenceNorm >= 3*sqrt((W*H).toDouble())) { "Player name is too faint. Select a clear HUD name." } }

    fun matches(rgb: ByteArray): Boolean {
        val current = feature(rgb)
        val currentNorm = norm(current)
        if (currentNorm < 3*sqrt((W*H).toDouble())) return false
        if (currentNorm/referenceNorm !in .40..2.50) return false
        for (dy in -2..2) for (dx in -3..3) {
            var dot = 0.0
            for (y in 3 until H-3) for (x in 3 until W-3) {
                val yy = y+dy; val xx = x+dx
                if (yy in 0 until H && xx in 0 until W) dot += reference[y*W+x]*current[yy*W+xx]
            }
            if (dot/(referenceNorm*currentNorm) >= THRESHOLD) return true
        }
        return false
    }
}
