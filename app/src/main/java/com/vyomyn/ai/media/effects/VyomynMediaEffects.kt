package com.vyomyn.ai.media.effects

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.SingleColorLut
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import com.vyomyn.ai.domain.editing.TimelineEditorEngine
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ImageOverlayItem
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.MotionEffectType
import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.TextOverlayItem
import com.vyomyn.ai.domain.model.TransitionType
import com.vyomyn.ai.domain.model.VideoClip
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * GPU-accelerated 4x4 RGBA color grading matrix implementing Brightness, Exposure, Contrast,
 * Saturation, Temperature, Tint, Highlights/Shadows lift, and HSL saturation/lightness.
 */
@OptIn(UnstableApi::class)
class VyomynColorMatrixEffect(private val grade: ColorGradeSettings) : RgbMatrix {
    private val matrix: FloatArray = buildColorMatrix4x4(grade)

    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = matrix

    companion object {
        fun buildColorMatrix4x4(grade: ColorGradeSettings): FloatArray {
            val expFactor = 2.0.pow(grade.exposure.toDouble() * 0.9).toFloat()
            val contrast = (1f + grade.contrast * 0.85f).coerceIn(0.2f, 2.5f)
            val sat = (1f + grade.saturation + grade.hslSaturation * 0.6f).coerceIn(0f, 2.5f)
            val brightOffset = (grade.brightness * 0.35f) + (grade.hslLightness * 0.25f) +
                (grade.shadows * 0.12f) + (grade.highlights * 0.08f)

            val tempR = 1f + grade.temperature * 0.22f
            val tempB = 1f - grade.temperature * 0.22f
            val tintG = 1f - grade.tint * 0.18f

            val lumaR = 0.2126f
            val lumaG = 0.7152f
            val lumaB = 0.0722f
            val invSat = 1f - sat

            val sr = invSat * lumaR
            val sg = invSat * lumaG
            val sb = invSat * lumaB

            val scale = expFactor * contrast
            val translate = brightOffset + 0.5f * (1f - contrast)

            // Column-major 4x4 matrix expected by OpenGL / Media3 RgbMatrix
            return floatArrayOf(
                (sr + sat) * scale * tempR, sr * scale * tintG, sr * scale * tempB, 0f,
                sg * scale * tempR, (sg + sat) * scale * tintG, sg * scale * tempB, 0f,
                sb * scale * tempR, sb * scale * tintG, (sb + sat) * scale * tempB, 0f,
                translate, translate, translate, 1f
            )
        }
    }
}

/**
 * GPU Fade / Dissolve transition shader matrix operating at clip boundaries in microsecond time.
 */
@OptIn(UnstableApi::class)
class VyomynTransitionFadeEffect(
    private val clipDurationUs: Long,
    private val fadeInUs: Long,
    private val fadeOutUs: Long
) : RgbMatrix {
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
        val inFactor = if (fadeInUs > 0L && presentationTimeUs < fadeInUs) {
            (presentationTimeUs.toFloat() / fadeInUs.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        val remaining = clipDurationUs - presentationTimeUs
        val outFactor = if (fadeOutUs > 0L && remaining < fadeOutUs) {
            (remaining.toFloat() / fadeOutUs.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        val f = minOf(inFactor, outFactor)
        return floatArrayOf(
            f, 0f, 0f, 0f,
            0f, f, 0f, 0f,
            0f, 0f, f, 0f,
            0f, 0f, 0f, 1f
        )
    }
}

/**
 * Dynamic GPU MatrixTransformation handling Keyframe interpolation, Position/Scale/Rotation,
 * Zoom/Slide/Wipe transition motion, and Camera Shake / Zoom Pulse motion FX per frame timestamp.
 */
@OptIn(UnstableApi::class)
class VyomynKeyframeAndMotionMatrixEffect(
    private val clip: VideoClip
) : MatrixTransformation {

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val m = Matrix()
        val tf = TimelineEditorEngine.interpolateTransform(clip, presentationTimeUs)

        var scaleX = tf.scale
        var scaleY = tf.scale
        var tx = tf.positionX
        var ty = tf.positionY
        var rot = tf.rotationDegrees

        // Incoming geometric transition (Zoom / Slide / Wipe approximation)
        val inDur = clip.transitionIn.durationUs.coerceAtLeast(1L)
        if (presentationTimeUs < inDur) {
            val t = (presentationTimeUs.toFloat() / inDur.toFloat()).coerceIn(0f, 1f)
            val easeOut = 1f - (1f - t) * (1f - t)
            when (clip.transitionIn.type) {
                TransitionType.ZOOM -> {
                    val z = 1.35f - 0.35f * easeOut
                    scaleX *= z
                    scaleY *= z
                }
                TransitionType.SLIDE -> {
                    tx += (1f - easeOut) * 1.4f
                }
                TransitionType.WIPE -> {
                    scaleX *= (0.15f + 0.85f * easeOut)
                }
                else -> Unit
            }
        }

        // Motion FX (Shake, Zoom Pulse)
        val fx = clip.motionEffect
        if (fx.type != MotionEffectType.NONE && presentationTimeUs <= fx.durationUs) {
            val sec = presentationTimeUs / 1_000_000.0
            when (fx.type) {
                MotionEffectType.SHAKE -> {
                    val amp = 0.04f * fx.intensity
                    tx += (sin(sec * 52.0) * amp).toFloat()
                    ty += (cos(sec * 47.0) * amp).toFloat()
                    rot += (sin(sec * 39.0) * 2.5f * fx.intensity).toFloat()
                }
                MotionEffectType.ZOOM_PULSE -> {
                    val pulse = 1f + (sin(sec * 12.0).toFloat() * 0.08f * fx.intensity)
                    scaleX *= pulse
                    scaleY *= pulse
                }
                else -> Unit
            }
        }

        if (scaleX != 1f || scaleY != 1f) m.postScale(scaleX, scaleY)
        if (rot != 0f) m.postRotate(rot)
        if (tx != 0f || ty != 0f) m.postTranslate(tx, ty)
        return m
    }
}

/**
 * Supports constant playback speed and piecewise-linear Speed Ramp curves in Media3 Transformer.
 */
@OptIn(UnstableApi::class)
class VyomynSpeedProvider(
    private val clipDurationUs: Long,
    private val constantSpeed: Float,
    private val rampPoints: List<SpeedRampPoint>
) : SpeedProvider {

    override fun getSpeed(timeUs: Long): Float {
        if (rampPoints.size < 2) return constantSpeed.coerceIn(0.25f, 4.0f)
        val norm = (timeUs.toFloat() / clipDurationUs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
        if (norm <= rampPoints.first().normalizedPosition) return rampPoints.first().speed
        if (norm >= rampPoints.last().normalizedPosition) return rampPoints.last().speed

        val idx = rampPoints.indexOfFirst { it.normalizedPosition >= norm }.coerceAtLeast(1)
        val a = rampPoints[idx - 1]
        val b = rampPoints[idx]
        val span = (b.normalizedPosition - a.normalizedPosition).coerceAtLeast(0.0001f)
        val t = ((norm - a.normalizedPosition) / span).coerceIn(0f, 1f)
        return (a.speed + (b.speed - a.speed) * t).coerceIn(0.25f, 4.0f)
    }

    override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
        if (rampPoints.size < 2) return C.TIME_UNSET
        val stepUs = (clipDurationUs / 24L).coerceAtLeast(50_000L)
        val next = timeUs + stepUs
        return if (next >= clipDurationUs) C.TIME_UNSET else next
    }
}

/**
 * Real sample-accurate 16-bit PCM AudioProcessor for Volume (0%..200%), Mute, Fade In, and Fade Out.
 */
@OptIn(UnstableApi::class)
class VyomynGainFadeAudioProcessor(
    private val volume: Float,
    private val muted: Boolean,
    private val totalDurationUs: Long,
    private val fadeInUs: Long,
    private val fadeOutUs: Long
) : BaseAudioProcessor() {

    private var processedFrames: Long = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        processedFrames = 0L
    }

    override fun onReset() {
        processedFrames = 0L
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val output = replaceOutputBuffer(remaining)
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        val bytesPerFrame = channels * 2
        val frameCount = remaining / bytesPerFrame

        val baseGain = if (muted) 0f else volume.coerceIn(0f, 2.0f)

        for (frame in 0 until frameCount) {
            val timeUs = ((processedFrames + frame) * 1_000_000L) / sampleRate
            val inEnv = if (fadeInUs > 0L && timeUs < fadeInUs) {
                (timeUs.toFloat() / fadeInUs.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            val remUs = totalDurationUs - timeUs
            val outEnv = if (fadeOutUs > 0L && totalDurationUs > 0L && remUs < fadeOutUs) {
                (remUs.toFloat() / fadeOutUs.toFloat()).coerceIn(0f, 1f)
            } else {
                1f
            }
            val gain = baseGain * minOf(inEnv, outEnv)

            for (ch in 0 until channels) {
                val sample = inputBuffer.short.toInt()
                val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                output.putShort(scaled.toShort())
            }
        }
        processedFrames += frameCount
        output.flip()
    }
}

/**
 * Real .cube 3D LUT parser + built-in Obsidian/Esports 3D LUT generator producing Media3 SingleColorLut.
 */
object VyomynLutFactory {

    data class LutPreset(val id: String, val name: String)

    val builtInPresets = listOf(
        LutPreset("obsidian_cinema", "Obsidian Cinema"),
        LutPreset("amber_esports", "Amber Esports"),
        LutPreset("stealth_matte", "Stealth Matte"),
        LutPreset("frost_tactical", "Frost Tactical")
    )

    @OptIn(UnstableApi::class)
    fun createSingleColorLut(presetId: String?, customCubeFilePath: String?): SingleColorLut? {
        if (!customCubeFilePath.isNullOrBlank()) {
            parseCubeFile(File(customCubeFilePath))?.let { cube ->
                return runCatching { SingleColorLut.createFromCube(cube) }.getOrNull()
            }
        }
        if (presetId != null) {
            val cube = generatePresetCube(presetId, size = 17)
            return runCatching { SingleColorLut.createFromCube(cube) }.getOrNull()
        }
        return null
    }

    /**
     * Parses standard Adobe/Resolve .cube 3D LUT files into Media3's [R][G][B] int ARGB cube array.
     */
    fun parseCubeFile(file: File): Array<Array<IntArray>>? {
        if (!file.exists() || !file.canRead()) return null
        return runCatching {
            var size = 0
            val triples = ArrayList<Triple<Float, Float, Float>>()
            file.forEachLine { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                if (line.startsWith("LUT_3D_SIZE")) {
                    size = line.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: 0
                    return@forEachLine
                }
                val parts = line.split(Regex("\\s+"))
                if (parts.size == 3) {
                    val r = parts[0].toFloatOrNull()
                    val g = parts[1].toFloatOrNull()
                    val b = parts[2].toFloatOrNull()
                    if (r != null && g != null && b != null) {
                        triples.add(Triple(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f)))
                    }
                }
            }
            if (size < 2 || triples.size < size * size * size) return null
            val cube = Array(size) { Array(size) { IntArray(size) } }
            var idx = 0
            // .cube iterates R fastest, then G, then B
            for (b in 0 until size) {
                for (g in 0 until size) {
                    for (r in 0 until size) {
                        val (rr, gg, bb) = triples[idx++]
                        cube[r][g][b] = packRgb(rr, gg, bb)
                    }
                }
            }
            cube
        }.getOrNull()
    }

    private fun generatePresetCube(presetId: String, size: Int): Array<Array<IntArray>> {
        val cube = Array(size) { Array(size) { IntArray(size) } }
        val maxIdx = (size - 1).toFloat()
        for (r in 0 until size) {
            for (g in 0 until size) {
                for (b in 0 until size) {
                    val rf = r / maxIdx
                    val gf = g / maxIdx
                    val bf = b / maxIdx
                    val (or, og, ob) = when (presetId) {
                        "amber_esports" -> Triple(
                            (rf * 1.12f + 0.02f).coerceIn(0f, 1f),
                            (gf * 1.02f).coerceIn(0f, 1f),
                            (bf * 0.86f).coerceIn(0f, 1f)
                        )
                        "stealth_matte" -> Triple(
                            (0.06f + rf * 0.86f).coerceIn(0f, 1f),
                            (0.06f + gf * 0.86f).coerceIn(0f, 1f),
                            (0.08f + bf * 0.88f).coerceIn(0f, 1f)
                        )
                        "frost_tactical" -> Triple(
                            (rf * 0.90f).coerceIn(0f, 1f),
                            (gf * 1.02f).coerceIn(0f, 1f),
                            (bf * 1.15f + 0.03f).coerceIn(0f, 1f)
                        )
                        else -> Triple( // obsidian_cinema
                            (rf.pow(1.06f) * 1.08f).coerceIn(0f, 1f),
                            (gf.pow(1.08f) * 1.02f).coerceIn(0f, 1f),
                            (bf.pow(1.10f) * 0.95f).coerceIn(0f, 1f)
                        )
                    }
                    cube[r][g][b] = packRgb(or, og, ob)
                }
            }
        }
        return cube
    }

    private fun packRgb(r: Float, g: Float, b: Float): Int {
        val ri = (r * 255f).toInt().coerceIn(0, 255)
        val gi = (g * 255f).toInt().coerceIn(0, 255)
        val bi = (b * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }
}

/**
 * Builds Media3 OverlayEffect for Titles, Manual Captions, Watermarks, and Image / PiP overlays.
 */
@OptIn(UnstableApi::class)
object VyomynOverlayFactory {

    fun buildOverlayEffect(
        textOverlays: List<TextOverlayItem>,
        imageOverlays: List<ImageOverlayItem>,
        assetsById: Map<String, MediaAssetRef>
    ): OverlayEffect? {
        val overlays = ArrayList<TextureOverlay>()

        textOverlays.sortedBy { it.zOrder }.forEach { item ->
            val spannable = SpannableString(item.text).apply {
                setSpan(ForegroundColorSpan(item.colorArgb.toInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val rel = (item.fontSizeSp / 24f).coerceIn(0.6f, 2.8f)
                setSpan(RelativeSizeSpan(rel), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val settings = OverlaySettings.Builder()
                .setAlphaScale(item.transform.opacity.coerceIn(0f, 1f))
                .setBackgroundFrameAnchor(
                    item.transform.positionX.coerceIn(-0.9f, 0.9f),
                    (-item.transform.positionY).coerceIn(-0.9f, 0.9f)
                )
                .setScale(item.transform.scale.coerceIn(0.2f, 3.0f), item.transform.scale.coerceIn(0.2f, 3.0f))
                .setRotationDegrees(item.transform.rotationDegrees)
                .build()
            overlays.add(TextOverlay.createStaticTextOverlay(spannable, settings))
        }

        imageOverlays.sortedBy { it.zOrder }.forEach { item ->
            val asset = assetsById[item.assetId] ?: return@forEach
            val path = asset.managedCopyPath ?: return@forEach
            val bmp = decodeBoundedOverlayBitmap(path, maxEdge = 640) ?: return@forEach
            val settings = OverlaySettings.Builder()
                .setAlphaScale(item.transform.opacity.coerceIn(0f, 1f))
                .setBackgroundFrameAnchor(
                    item.transform.positionX.coerceIn(-0.9f, 0.9f),
                    (-item.transform.positionY).coerceIn(-0.9f, 0.9f)
                )
                .setScale(item.transform.scale.coerceIn(0.1f, 2.5f), item.transform.scale.coerceIn(0.1f, 2.5f))
                .setRotationDegrees(item.transform.rotationDegrees)
                .build()
            overlays.add(BitmapOverlay.createStaticBitmapOverlay(bmp, settings))
        }

        return if (overlays.isEmpty()) null else OverlayEffect(overlays)
    }

    private fun decodeBoundedOverlayBitmap(path: String, maxEdge: Int): Bitmap? {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            var sample = 1
            while ((opts.outWidth / sample) > maxEdge || (opts.outHeight / sample) > maxEdge) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }
}
