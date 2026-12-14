package com.vyomyn.ai.ghost

import com.vyomyn.ai.ghost.api.HudRegion
import kotlin.math.*

/** Offline qualification surface only. Original display RGB, 2400 x 1080.
 * No persistence across frames, no authority over EditNet. */
internal object GuardPixels {
    data class Damage(val pixels: Int,val arc: Int,val isolated: Int,val coverage: Int) {
        fun evidence(life: String) = AdvisoryGuards.damage(arc,isolated,life)
    }

    // The shared region contract also describes advisory HUD regions. Counter
    // calibration does not move HP or damage evidence with the kill counter.
    private val hpRegion = HudRegion(1068.0 / 2400, 988.0 / 1080, 1632.0 / 2400, 1069.0 / 1080)

    private fun sat(c: Int,delta: Int) = if (c==0) 0 else
        (delta*round(255.0*4096/c).toInt()+2048) shr 12

    fun life(rgb: IntArray,tick: Long,hud: Double): AdvisoryGuards.Sample {
        require(rgb.size==2400*1080)
        // HP_ROI after numpy ties-to-even coordinate conversion.
        val box = hpRegion.pixels(2400, 1080)
        val w = box.width
        val h = box.height
        val gray = IntArray(w*h)
        val saturation = IntArray(w*h)
        for (i in gray.indices) {
            val p = rgb[(box.top+i/w)*2400+box.left+i%w]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            gray[i] = (9798*r+19235*g+3735*b+16384) shr 15
            val v = maxOf(r,g,b)
            saturation[i] = sat(v,v-minOf(r,g,b))
        }
        var bright = 0
        var count = 0
        for (y in 28 until 77) for (x in 96 until 530) {
            count++
            if (gray[y*w+x]>=220) bright++
        }
        val side = IntArray(8)
        var supported = 0
        val columns = 96 until 505
        for (x in columns) {
            val u = x.toDouble()/w-.5
            val y = round((.475+1.10*u*u+.10*u)*h).toInt()
            var peak = 0
            for (k in -4..4) {
                val i = (y+k)*w+x
                if (saturation[i]<70) peak = max(peak,gray[i])
            }
            for (k in side.indices) side[k] = gray[(y+if(k<4) k-10 else k+3)*w+x]
            side.sort()
            if (peak>=180 && 2*peak-side[3]-side[4]>=60) supported++
        }
        return AdvisoryGuards.Sample(tick,hud,bright.toFloat()/count,supported.toFloat()/columns.count())
    }

    fun damage(rgb: IntArray): Damage {
        require(rgb.size==2400*1080)
        val counts = Array(26*3) { IntArray(72) }
        var pixels = 0
        // Exact area weights for 5 input pixels to 2 output pixels.
        for (y in 0 until 432) for (x in 0 until 960) {
            val dx = (x-480)/432.0
            val dy = (y-216)/432.0
            val radius = sqrt(dx*dx+dy*dy)
            if (radius !in .094.. .456) continue
            var r = 0; var g = 0; var b = 0
            for (j in 0..2) for (i in 0..2) {
                val p = rgb[(y*5/2+j)*2400+x*5/2+i]
                val weight = (if(i==2*(1-x%2)) 1 else 2)*(if(j==2*(1-y%2)) 1 else 2)
                r += ((p shr 16) and 255)*weight
                g += ((p shr 8) and 255)*weight
                b += (p and 255)*weight
            }
            r = (r+12)/25; g = (g+12)/25; b = (b+12)/25
            val d = r-min(g,b)
            if (r<130 || r-g<45 || r-b<45 || sat(r,d)<120) continue
            val hue = ((g-b)*round(30.0*4096/d).toInt()+2048) shr 12
            if (abs(hue)>10) continue
            val bin = (((Math.toDegrees(atan2(dy,dx))+360)%360)/5).toInt()
            val annulus = radius in .15.. .40
            if (annulus) pixels++
            for (k in 0..25) {
                val delta = radius-(.15+k*.01)
                if (annulus && abs(delta)<=.008) counts[k*3][bin]++
                if (-delta in .025.. .055) counts[k*3+1][bin]++
                if (delta in .025.. .055) counts[k*3+2][bin]++
            }
        }
        var arc = 0; var isolated = 0; var coverage = 0
        for (k in 0..75 step 3) {
            var run = 0; var clean = 0
            coverage = max(coverage,counts[k].count { it>=2 })
            for (j in 0 until 144) {
                val i = j%72
                val c = counts[k][i]
                run = if (c>=2) run+1 else 0
                clean = if (c>=2 && 2*counts[k+1][i]<=c && 2*counts[k+2][i]<=c) clean+1 else 0
                arc = max(arc,run)
                isolated = max(isolated,clean)
            }
        }
        return Damage(pixels,min(72,arc)*5,min(72,isolated)*5,coverage*5)
    }
}
