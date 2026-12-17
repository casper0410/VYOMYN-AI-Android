package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.api.HudRegion
import kotlin.math.abs
import kotlin.math.roundToInt

/** Search the name portion of the calibrated HUD, excluding icon and counter.
 * Native samples use the same 500x43 strip at any upright input resolution.
 * This is text-region localization, not OCR or automatic identity recognition. */
internal object V1NameAlignment {
    const val W=500
    const val H=43
    const val NAME_END=285

    fun zone(layout:V1HudLayout,counter:HudRegion):HudRegion {
        val strip=layout.strip(counter)
        return HudRegion(strip.left,strip.top,strip.left+(strip.right-strip.left)*NAME_END/W,strip.bottom)
    }
    fun hint(layout:V1HudLayout,counter:HudRegion,x:Double,y:Double):HudRegion {
        val z=zone(layout,counter)
        val w=(z.right-z.left)*.30
        val l=(x-w/2).coerceIn(z.left,z.right-w)
        return HudRegion(l,z.top,l+w,z.bottom)
    }

    /** Stable positive blue contrast suppresses the tinted name bar. Group letters
     * across small gaps, then retain the full group closest to the user's hint. */
    fun locate(layout:V1HudLayout,counter:HudRegion,rough:HudRegion,frames:List<ByteArray>):HudRegion? {
        if(frames.size<3) return null
        val strip=layout.strip(counter)
        val z=zone(layout,counter)
        val cx=(rough.left+rough.right)/2
        val cy=(rough.top+rough.bottom)/2
        if(cx !in z.left..z.right || cy !in z.top-(z.bottom-z.top)..z.bottom+(z.bottom-z.top)) return null
        val target=((cx-strip.left)/(strip.right-strip.left)*W).roundToInt()
        val stable=IntArray(W*H)
        for(rgb in frames) {
            require(rgb.size==W*H*3)
            val stride=W+1
            val integral=IntArray(stride*(H+1))
            for(y in 0 until H) {
                var sum=0
                for(x in 0 until W) {
                    sum+=rgb[(y*W+x)*3+2].toInt() and 255
                    integral[(y+1)*stride+x+1]=integral[y*stride+x+1]+sum
                }
            }
            for(y in 3 until H-3) for(x in 2 until NAME_END-2) {
                val l=maxOf(0,x-4);val r=minOf(W,x+5)
                val t=maxOf(0,y-4);val b=minOf(H,y+5)
                val mean=(integral[b*stride+r]-integral[t*stride+r]-integral[b*stride+l]+integral[t*stride+l]).toDouble()/((r-l)*(b-t))
                val blue=rgb[(y*W+x)*3+2].toInt() and 255
                if(blue-mean>=14) stable[y*W+x]++
            }
        }
        val threshold=maxOf(3,(frames.size*2+2)/3)
        val active=(2 until NAME_END-2).filter { x ->
            (3 until H-3).count { y -> stable[y*W+x]>=threshold }>=2
        }
        if(active.isEmpty()) return null
        val groups=mutableListOf<MutableList<Int>>()
        for(x in active) {
            val last=groups.lastOrNull()
            if(last==null || x-last.last()>12) groups.add(mutableListOf(x)) else last.add(x)
        }
        val group=groups.filter { it.size>=8 && it.last()-it.first()>=12 }
            .minByOrNull { g ->
                val distance=when { target<g.first()->g.first()-target;target>g.last()->target-g.last();else->0 }
                distance*1000+abs(target-(g.first()+g.last())/2)
            } ?: return null
        // Reject unrelated text distant from a precise tap. Broad suggested regions
        // may encompass the whole name zone.
        val tolerance=maxOf(20,((rough.right-rough.left)/(strip.right-strip.left)*W/2).roundToInt())
        if(target<group.first()-tolerance || target>group.last()+tolerance) return null
        val l=maxOf(0,group.first()-5)
        val r=minOf(NAME_END,group.last()+6)
        val w=strip.right-strip.left
        return HudRegion(strip.left+w*l/W,strip.top,strip.left+w*r/W,strip.bottom)
    }
}
