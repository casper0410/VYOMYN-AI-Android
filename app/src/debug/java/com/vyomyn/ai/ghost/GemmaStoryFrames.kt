package com.vyomyn.ai.ghost

import android.content.Context
import android.graphics.Bitmap
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.creative.GemmaStoryboard
import com.vyomyn.ai.ghost.creative.StoryFrame
import com.vyomyn.ai.ghost.creative.StoryImage
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal fun readGemmaFrames(context: Context, video: MediaAssetRef, frames: List<StoryFrame>,
                             check: () -> Unit): List<StoryImage> {
    require(frames.size <= GemmaStoryboard.MAX_IMAGES)
    val decoder = ReplayDecoder(context, video, check)
    val full = HudRegion(0.0, 0.0, 1.0, 1.0)
    val result = mutableListOf<StoryImage>()
    for (scene in frames.groupBy { it.clip }.values) {
        val byTime = scene.associateBy { it.ptsUs }
        decoder.decodeVisual(scene.first().ptsUs, scene.last().ptsUs) { us, image, rotation ->
            val frame = byTime[us] ?: return@decodeVisual
            val rect = image.cropRect
            val swapped = rotation == 90 || rotation == 270
            val w = if (swapped) rect.height() else rect.width()
            val h = if (swapped) rect.width() else rect.height()
            val scale = 384.0 / maxOf(w, h)
            val outW = (w * scale).roundToInt().coerceAtLeast(1)
            val outH = (h * scale).roundToInt().coerceAtLeast(1)
            val rgb = ReplayCrop(rect.width(), rect.height(), rotation, full, outW, outH).extract(image)
            val pixels = IntArray(outW * outH) { i ->
                0xff000000.toInt() or ((rgb[3*i].toInt() and 255) shl 16) or
                    ((rgb[3*i + 1].toInt() and 255) shl 8) or (rgb[3*i + 2].toInt() and 255)
            }
            val bitmap = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
            try {
                val jpeg = ByteArrayOutputStream()
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 83, jpeg) && jpeg.size() <= 160_000)
                result += StoryImage(frame, jpeg.toByteArray())
            } finally {
                bitmap.recycle()
            }
        }
    }
    require(result.map { it.frame } == frames) { "Storyboard decoder did not reproduce the required presentation timestamps." }
    return result
}
