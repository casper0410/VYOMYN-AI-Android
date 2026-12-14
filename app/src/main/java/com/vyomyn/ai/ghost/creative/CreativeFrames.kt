package com.vyomyn.ai.ghost.creative

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.vyomyn.ai.domain.model.ProjectDocument
import java.security.MessageDigest
import kotlin.math.*

/** Bounded analysis only. No full-resolution intermediate movie or GL-thread seeks. */
internal class CreativeFrames private constructor(
    val plan: Direction.Plan, val edges: Map<Long, Bitmap>, val sides: Map<Long,Boolean>,
    val star: Bitmap?,val slash: Bitmap?
) {
    companion object {
        private fun asset(context: Context,name: String,sha: String): Bitmap? = runCatching {
            val bytes = context.assets.open("ghost_art/$name.png").use { it.readBytes() }
            require(bytes.size <= 512000)
            require(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == sha)
            BitmapFactory.decodeByteArray(bytes,0,bytes.size)?.takeIf { it.hasAlpha() }
        }.getOrNull()

        // Pinned first three catalog matches per term, from Step 55 discover.py.
        private val catalog = mapOf(
            "slash_01" to "ebe034d985eff38bcc5191317aa117997eb0e2ebf5a2988395dea056e0d84a5f",
            "slash_02" to "37a55c91023d5130ea816d2bd1f5083fe5230842e8308823fd957d38ad15145f",
            "slash_03" to "cbb7e33ba865f2471d8d08c0702e6ab2f3a86da0addbb4f168c212e21d40ef16",
            "star_01" to "4cd179dbc319bfbe13a685abc6f3f4e8e668f4e1aff828bd86baddf0d20c72a7",
            "star_02" to "75f4e34f3f0d8ab1af638961f9913747a3dfd89e42f1c0328be181019ec17d1e",
            "star_03" to "ee04ebd6450811a52665134b363fedc1cc95e56b07910e90b37bd57d7fd79320",
        )
        private fun choose(ctx: Context,term: String,guard: () -> Unit): Bitmap? {
            val licence = runCatching { ctx.assets.open("ghost_art/LICENSE.txt").use { it.readBytes() } }
                .getOrNull() ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest(licence).joinToString("") { "%02x".format(it) }
            if (digest != "7edd59126c258e602e69905a0517cf51bedea489b1a69eb06a77edee1769e81e") return null
            var best: Bitmap? = null
            var score = -1.0
            for ((name,pin) in catalog) {
                if (!name.startsWith(term+"_")) continue
                guard()
                val b = asset(ctx,name,pin) ?: continue
                var blank = 0; var solid = 0; var peak = 0
                val row = IntArray(b.width)
                for (y in 0 until b.height) {
                    b.getPixels(row,0,b.width,0,y,b.width,1)
                    for (pixel in row) {
                        val a = Color.alpha(pixel)
                        if (a < 10.2) blank++
                        if (a > 153) solid++
                        peak = max(peak,a)
                    }
                }
                val n = b.width.toDouble()*b.height
                val clear = blank/n
                val goal = if (term=="star") .9 else .8
                val quality = min(1.0,b.width/512.0)*.2+.3*peak/255+.5*(1-abs(clear-goal))
                if (clear>=.22 && peak>=.55*255 && solid/n>=.001 && quality>score) {
                    best?.recycle()
                    best = b
                    score = quality
                } else b.recycle()
            }
            return best
        }

        /** MediaMetadataRetriever fits the picture within its requested bounds.
         * Sample in normalized display coordinates even when either dimension is smaller. */
        internal fun titlePixels(frame: Bitmap): IntArray {
            val sample = if (frame.width == 128 && frame.height == 58) frame
                else Bitmap.createScaledBitmap(frame, 128, 58, true)
            try {
                return IntArray(128 * 58).also { sample.getPixels(it, 0, 128, 0, 0, 128, 58) }
            } finally {
                if (sample !== frame) sample.recycle()
            }
        }

        fun prepare(ctx: Context,doc: ProjectDocument,plan: Direction.Plan,check: () -> Unit): CreativeFrames {
            val source = doc.assets.single { it.id == doc.montagePlan?.assetId }
            val images = mutableMapOf<Long,Bitmap>()
            val sides = mutableMapOf<Long,Boolean>()
            val retriever = MediaMetadataRetriever()
            try {
                val path = source.managedCopyPath
                if (!path.isNullOrBlank()) retriever.setDataSource(path)
                else retriever.setDataSource(ctx,Uri.parse(source.uriString))
                fun frame(t: Long): Bitmap {
                    check()
                    return requireNotNull(retriever.getScaledFrameAtTime(t,
                        MediaMetadataRetriever.OPTION_CLOSEST,128,58)) { "Missing creative edge frame" }
                }
                // Two small plates per join, at most 4 MiB of RGBA pixels.
                for (join in plan.joins.take(64)) {
                    val before = frame(join.before-8333)
                    val after = frame(join.after)
                    images[-join.us] = after
                    images[join.us] = before
                }
                for (q in plan.accents.filter { it.kind != "shutter" }) {
                    val samples = mutableListOf<IntArray>()
                    for (t in q.start until q.end step 100000L) {
                        val clip = doc.videoClips.firstOrNull { t in it.timelineStartUs until it.timelineEndUs } ?: continue
                        val b = frame(clip.sourceStartUs+t-clip.timelineStartUs)
                        val p = try {
                            titlePixels(b)
                        } finally {
                            b.recycle()
                        }
                        for (i in p.indices) p[i] = (77*Color.red(p[i])+150*Color.green(p[i])+29*Color.blue(p[i])) shr 8
                        samples.add(p)
                    }
                    if (samples.isEmpty()) continue
                    fun cost(x: Int): Double {
                        var result = 0.0
                        for (y in 20..46) for (c in x until x+34) {
                            val i = y*128+c
                            val m = samples.sumOf { it[i] }.toDouble()/samples.size
                            result += sqrt(samples.sumOf { (it[i]-m).pow(2) }/samples.size)+.06*m
                            if (c>x) result += samples.sumOf { abs(it[i]-it[i-1]) }*34.0/(33*samples.size)
                        }
                        return result
                    }
                    sides[q.us] = cost(91)<cost(3)
                }
            } finally { retriever.release() }
            return CreativeFrames(plan,images,sides,
                if (sides.isNotEmpty()) choose(ctx,"star",check) else null,
                if (plan.accents.any { it.kind=="shutter" }) choose(ctx,"slash",check) else null)
        }
    }
}
