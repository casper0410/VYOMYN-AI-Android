package com.vyomyn.ai.ghost

import kotlin.math.sqrt

/** Offline identity template from the user's selected name field. No OCR, player
 * training or global identity persistence. A mismatch is unknown/foreign, never a kill. */
internal class PovGuard(rgb: ByteArray) {
    companion object {
        const val W = 160
        const val H = 36
        private const val THRESHOLD = .70
        private fun feature(rgb: ByteArray, output: DoubleArray, horizontal: DoubleArray) {
            require(rgb.size == W * H * 3)
            fun reflect(p: Int, n: Int) = if (p < 0) -p else if (p >= n) 2*n-p-2 else p
            fun blue(x: Int,y: Int) = (rgb[(reflect(y,H)*W+reflect(x,W))*3+2].toInt() and 255).toDouble()
            // Separable 9x9 local blue-channel mean suppresses the changing yellow panel.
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
        }
        private fun norm(a: DoubleArray) = sqrt(a.sumOf { it*it })
    }
    private val horizontal = DoubleArray(W * H)
    private val reference = DoubleArray(W * H).also { feature(rgb, it, horizontal) }
    private val current = DoubleArray(W * H)
    private val referenceNorm = norm(reference)
    private val active = reference.indices.filter { reference[it] > 0.0 }.toIntArray()
    init { require(referenceNorm >= 3*sqrt((W*H).toDouble())) { "Player name is too faint. Select a clear HUD name." } }

    fun matches(rgb: ByteArray): Boolean {
        feature(rgb, current, horizontal)
        val currentNorm = norm(current)
        if (currentNorm < 3*sqrt((W*H).toDouble())) return false
        if (currentNorm/referenceNorm !in .40..2.50) return false
        val minimumDot = THRESHOLD * referenceNorm * currentNorm
        fun matchesOffset(offset: Int): Boolean {
            var dot = 0.0
            for (i in active) dot += reference[i] * current[i + offset]
            return dot >= minimumDot
        }
        if (matchesOffset(0)) return true
        for (dy in -2..2) for (dx in -3..3) {
            if ((dx != 0 || dy != 0) && matchesOffset(dy * W + dx)) return true
        }
        return false
    }
}
