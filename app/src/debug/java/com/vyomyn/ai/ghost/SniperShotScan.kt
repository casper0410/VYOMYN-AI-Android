package com.vyomyn.ai.ghost

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaFormat
import android.util.Log
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.feature.diagnostics.BenchmarkTrace
import com.vyomyn.ai.ghost.api.CounterChange
import com.vyomyn.ai.ghost.edit.MontagePlan
import com.vyomyn.ai.ghost.sniper.ShotAudio
import com.vyomyn.ai.ghost.sniper.ShotImpactDetector
import com.vyomyn.ai.ghost.sniper.ShotVision
import com.vyomyn.ai.ghost.sniper.ShotVisualFrame
import com.vyomyn.ai.ghost.sniper.SniperImpact
import com.vyomyn.ai.ghost.sniper.TICKS_PER_MS
import com.vyomyn.ai.media.audio.VyomynMultiTrackAudioMixer
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Narrow, source-clock-only pass. Decoders run serially under the MontageService lease. */
internal fun detectSniperImpacts(context: Context, video: MediaAssetRef, plan: MontagePlan,
                                 presentation: LongArray, excludedCounters: List<CounterChange>,
                                 check: () -> Unit): List<SniperImpact> {
    if (!video.hasAudio) return emptyList()
    var decodeBudget = 90_000 * TICKS_PER_MS
    val decoder = ReplayDecoder(context, video, check)
    val impacts = mutableListOf<SniperImpact>()
    for (window in ShotImpactDetector.windows(plan)) {
        check()
        fun report(stage: String, detail: String) {
            BenchmarkTrace.detail("shot.$stage", JSONObject()
                .put("startTick", window.startTick).put("endTick", window.endTick)
                .put("events", window.events.joinToString(",") { "${it.after}@${it.firstChangedTick}" })
                .put("detail", detail))
            if (stage == "result") Log.d("GhostShot", "${window.startTick}..${window.endTick} $detail")
        }
        val length = window.endTick - window.startTick
        if (length > 9_000 * TICKS_PER_MS || window.events.size > 32) {
            report("result", "window-limit")
            continue
        }
        if (length > decodeBudget) {
            report("result", "decode-budget")
            break
        }
        decodeBudget -= length
        try {
            val trace = if (BenchmarkTrace.enabled) ::report else null
            val audio = ShotAudio(trace)
            val fromUs = window.startTick / 6
            val throughUs = window.endTick / 6
            val audioClip = AudioClip(assetId = video.id, label = video.displayName,
                sourceStartUs = fromUs, sourceEndUs = throughUs + 1)
            VyomynMultiTrackAudioMixer.decode(context, video, audioClip, null, check,
                observer = VyomynMultiTrackAudioMixer.PcmObserver(audio::accept))
            val impulses = audio.transients().filter { it.tick in window.startTick..window.endTick }
            if (impulses.isEmpty()) {
                report("result", "no-pcm-transient")
                continue
            }
            val vision = ShotVision()
            val frames = mutableListOf<ShotVisualFrame>()
            val start = presentation.binarySearch(window.startTick).let { if (it < 0) -it - 1 else it }
            var cursor = start
            decoder.decodeVisual(fromUs, throughUs) { us, image, rotation ->
                val tick = Math.multiplyExact(us, 6L)
                require(cursor in start until presentation.lastIndex && presentation[cursor] == tick) {
                    "Sniper decode did not match the pinned video presentation index"
                }
                require(frames.size < 2400) { "Sniper evidence window has too many decoded frames" }
                cursor++
                frames += observe(vision, tick, image, rotation, decoder.colorRange)
            }
            if (cursor < presentation.lastIndex && presentation[cursor] <= window.endTick) {
                report("result", "incomplete-presentation-index")
                continue
            }
            val result = ShotImpactDetector.analyze(window, impulses, frames, plan, excludedCounters, trace)
            report("result", "impulses=${impulses.size} frames=${frames.size} decoder=${decoder.name} range=${decoder.colorRange} outcome=${result.reason ?: "verified:${result.impacts.map { it.evidenceId }}"}")
            impacts += result.impacts
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: IOException) {
            report("result", "decode-io: ${failure.javaClass.simpleName}")
            check() // Propagate resource and thermal shutdown at the shared checkpoint.
        } catch (failure: IllegalArgumentException) {
            report("result", "decode-argument: ${failure.message}")
            check()
        } catch (failure: IllegalStateException) {
            report("result", "decode-state: ${failure.message}")
            check()
        }
    }
    return impacts
}

private fun observe(vision: ShotVision, tick: Long, image: Image, rotation: Int, colorRange: Int): ShotVisualFrame {
    require(image.format == ImageFormat.YUV_420_888)
    val rect = image.cropRect
    val y = image.planes[0]
    val plane = Plane(y.buffer, y.rowStride, y.pixelStride)
    val v = image.planes[2]
    val chroma = Plane(v.buffer, v.rowStride, v.pixelStride)
    val width = rect.width()
    val height = rect.height()
    val sideways = rotation == 90 || rotation == 270
    fun storage(x: Int, row: Int): Pair<Int, Int> {
        val sx = when (rotation) {
            0 -> x
            90 -> row
            180 -> width - 1 - x
            else -> width - 1 - row
        }
        val sy = when (rotation) {
            0 -> row
            90 -> height - 1 - x
            180 -> height - 1 - row
            else -> x
        }
        return (rect.left + sx) to (rect.top + sy)
    }
    val dw = if (sideways) height else width
    val dh = if (sideways) width else height
    val red: ((Int, Int) -> Int)? = if (colorRange == MediaFormat.COLOR_RANGE_LIMITED ||
        colorRange == MediaFormat.COLOR_RANGE_FULL) { x, row ->
        val (sx, sy) = storage(x, row)
        val value = chroma.read(sx / 2, sy / 2)
        if (colorRange == MediaFormat.COLOR_RANGE_FULL) value
        else (128 + (value - 128) * 255 / 224).coerceIn(0, 255)
    } else null
    return vision.observe(tick, dw, dh, redChroma = red) { x, row ->
        val (sx, sy) = storage(x, row)
        plane.read(sx, sy)
    }
}
