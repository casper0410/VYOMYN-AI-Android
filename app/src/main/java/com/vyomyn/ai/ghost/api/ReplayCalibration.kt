package com.vyomyn.ai.ghost.api

import android.graphics.Bitmap
import com.vyomyn.ai.domain.model.MediaAssetRef
import kotlin.math.round
import kotlinx.serialization.Serializable

/** Edges in the upright display, independent of storage rotation and preview size. */
@Serializable
data class HudRegion(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    init {
        require(left in 0.0..1.0 && top in 0.0..1.0 && right in 0.0..1.0 && bottom in 0.0..1.0)
        require(left < right && top < bottom)
    }

    fun pixels(width: Int, height: Int): PixelRegion {
        require(width > 0 && height > 0)
        return PixelRegion(round(left * width).toInt(), round(top * height).toInt(),
            round(right * width).toInt(), round(bottom * height).toInt())
    }
}

/** CounterNet expects centered digits with surrounding HUD background in a 100 × 43 field. */
internal val REPLAY_COUNTER_FIELD = HudRegion(.9458, .9120, .9875, .9519)

internal fun HudRegion.counterField(): HudRegion {
    val width = REPLAY_COUNTER_FIELD.right - REPLAY_COUNTER_FIELD.left
    val height = REPLAY_COUNTER_FIELD.bottom - REPLAY_COUNTER_FIELD.top
    val centerX = (left + right) / 2
    val centerY = (top + bottom) / 2
    // A tight selection of either one or two digits in the immersive counter
    // maps to the same training field. Other placements retain their selected center.
    if (centerX in REPLAY_COUNTER_FIELD.left..REPLAY_COUNTER_FIELD.right &&
        centerY in REPLAY_COUNTER_FIELD.top..REPLAY_COUNTER_FIELD.bottom) return REPLAY_COUNTER_FIELD
    val x = (centerX - width / 2).coerceIn(0.0, 1.0 - width)
    val y = (centerY - height / 2).coerceIn(0.0, 1.0 - height)
    return HudRegion(x, y, (x + width).coerceAtMost(1.0), (y + height).coerceAtMost(1.0))
}

data class PixelRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

@Serializable
data class ReplayHudProfile(val slot: Int, val counter: HudRegion,
    val povRegion: HudRegion? = null, val povTimeUs: Long? = null) {
    init { require(slot in 1..2); require((povRegion == null) == (povTimeUs == null)); require(povTimeUs == null || povTimeUs >= 0) }
}

interface ReplayCalibration {
    suspend fun profiles(): List<ReplayHudProfile>
    suspend fun verify(asset: MediaAssetRef): ReplayHudProfile?
    suspend fun preview(asset: MediaAssetRef, timeUs: Long): Bitmap?
    suspend fun confirm(asset: MediaAssetRef, timeUs: Long, counter: HudRegion, slot: Int): ReplayHudProfile?
    suspend fun reset()
}
