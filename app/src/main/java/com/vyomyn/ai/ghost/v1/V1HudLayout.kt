package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.HudRegion
import kotlinx.serialization.Serializable

/** The two calibrated fields are independently selected by the user. No HUD locator.
 * Resolution can scale only at the identical upright aspect ratio; 720p is excluded.
 */
@Serializable
internal data class V1HudLayout(val width: Int, val height: Int) {
    init { require(width >= height && height >= 1080) { "Use landscape 1080p or higher gameplay" } }
    fun compatible(other: V1HudLayout): Boolean =
        width.toLong()*other.height == other.width.toLong()*height

    fun strip(counter: HudRegion): HudRegion {
        // 100x43 counter is at x=390 of the 500x43 reference strip.
        val w=counter.right-counter.left
        val h=counter.bottom-counter.top
        require(kotlin.math.abs(w*width/(h*height)-100.0/43.0)<=.12) {
            "Select the full counter field with its background, not just the digits"
        }
        val left=counter.left-3.9*w
        val right=counter.right+.1*w
        require(left>=0.0 && right<=1.0) { "Counter context lies outside the display" }
        return HudRegion(left,counter.top,right,counter.bottom)
    }
}
