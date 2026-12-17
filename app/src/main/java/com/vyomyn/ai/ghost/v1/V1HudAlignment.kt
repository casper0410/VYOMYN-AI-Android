package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.REPLAY_COUNTER_FIELD
import kotlin.math.abs

/** User selection is a hint, never a model input. All candidates preserve the trained aspect. */
internal object V1HudAlignment {
    fun hint(layout: V1HudLayout, x: Double, y: Double): HudRegion {
        val h = .0399
        val w = h * layout.height / layout.width * (100.0 / 43.0)
        val left = (x - w / 2).coerceIn(0.0, 1.0 - w)
        val top = (y - h / 2).coerceIn(0.0, 1.0 - h)
        return HudRegion(left, top, left + w, top + h)
    }

    fun distinct(a: HudRegion, b: HudRegion): Boolean =
        abs((a.left+a.right-b.left-b.right)/2)>minOf(a.right-a.left,b.right-b.left)*.5 ||
            abs((a.top+a.bottom-b.top-b.bottom)/2)>minOf(a.bottom-a.top,b.bottom-b.top)*.5

    fun candidates(layout: V1HudLayout, rough: HudRegion): List<HudRegion> {
        val out = linkedMapOf<List<Int>, HudRegion>()
        val x = (rough.left + rough.right) / 2
        val y = (rough.top + rough.bottom) / 2
        val h0 = .0399
        val h1 = (rough.bottom - rough.top).coerceIn(h0 * .70, h0 * 1.35)
        val referenceX = (REPLAY_COUNTER_FIELD.left + REPLAY_COUNTER_FIELD.right) / 2
        val referenceY = (REPLAY_COUNTER_FIELD.top + REPLAY_COUNTER_FIELD.bottom) / 2
        fun add(cx: Double, cy: Double, h: Double) {
            val w = h * layout.height / layout.width * (100.0 / 43.0)
            val l = cx - w / 2
            val t = cy - h / 2
            val r = cx + w / 2
            val b = cy + h / 2
            if (l < 0 || t < 0 || r > 1 || b > 1 || l - 3.9 * w < 0 || r + .1 * w > 1) return
            val region = HudRegion(l, t, r, b)
            val strip = layout.strip(region).pixels(layout.width, layout.height)
            out.putIfAbsent(listOf(strip.left, strip.top, strip.right, strip.bottom), region)
        }
        // Fast path: the original trained replay placement, only when the hint is nearby.
        if (abs(x - referenceX) <= .045 && abs(y - referenceY) <= .05) add(referenceX, referenceY, h0)
        add(x, y, h0)
        add(x, y, h1)
        val scales = listOf(1.0, .9, 1.1, .8, 1.2, .7, 1.35)
        val dxs = listOf(0.0, -.10, .10, -.20, .20, -.30, .30)
        val dys = listOf(0.0, -.15, .15, -.30, .30)
        val w0 = h0 * layout.height / layout.width * (100.0 / 43.0)
        for (scale in scales) for (dx in dxs) for (dy in dys) {
            add(x + dx * w0, y + dy * h0, h0 * scale)
        }
        return out.values.toList()
    }
}
