package com.vyomyn.ai.media.effects

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.SingleColorLut
import androidx.media3.effect.TextureOverlay
import com.vyomyn.ai.R
import com.vyomyn.ai.domain.editing.TimelineEditorEngine
import com.vyomyn.ai.domain.editing.TimelineTimeMap
import com.vyomyn.ai.domain.model.ColorGradeSettings
import com.vyomyn.ai.domain.model.ImageOverlayItem
import com.vyomyn.ai.domain.model.MaskConfig
import com.vyomyn.ai.domain.model.MaskShape
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.MotionEffectType
import com.vyomyn.ai.domain.model.SpeedRampPoint
import com.vyomyn.ai.domain.model.TextAnimationType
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
 * Saturation, Temperature, and Tint. Non-linear Highlights/Shadows, HSL, and Sharpness are
 * executed in [VyomynUnifiedVideoEffect] (Audit E22).
 */
@OptIn(UnstableApi::class)
class VyomynColorMatrixEffect(private val grade: ColorGradeSettings) : RgbMatrix {
    private val matrix: FloatArray = buildColorMatrix4x4(grade)

    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = matrix

    companion object {
        fun buildColorMatrix4x4(grade: ColorGradeSettings): FloatArray {
            val expFactor = 2.0.pow(grade.exposure.toDouble() * 0.9).toFloat()
            val contrast = (1f + grade.contrast * 0.85f).coerceIn(0.2f, 2.5f)
            val sat = (1f + grade.saturation).coerceIn(0f, 2.5f)
            val brightOffset = grade.brightness * 0.35f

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
 * Zoom/Slide/Wipe transition motion (incoming & outgoing), and Shake/Zoom Pulse motion FX.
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

        val inDur = clip.transitionIn.durationUs.coerceAtLeast(1L)
        if (clip.transitionIn.type != TransitionType.NONE && presentationTimeUs < inDur) {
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

        val outDur = clip.transitionOut.durationUs.coerceAtLeast(1L)
        val remainingUs = clip.timelineDurationUs - presentationTimeUs
        if (clip.transitionOut.type != TransitionType.NONE && remainingUs in 0L..outDur) {
            val t = (1f - (remainingUs.toFloat() / outDur.toFloat())).coerceIn(0f, 1f)
            val easeIn = t * t
            when (clip.transitionOut.type) {
                TransitionType.ZOOM -> {
                    val z = 1f + 0.35f * easeIn
                    scaleX *= z
                    scaleY *= z
                }
                TransitionType.SLIDE -> {
                    tx -= easeIn * 1.4f
                }
                TransitionType.WIPE -> {
                    scaleX *= (1f - 0.85f * easeIn)
                }
                else -> Unit
            }
        }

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
 * Supports constant playback speed and piecewise Speed Ramp curves using the canonical [TimelineTimeMap]
 * so preview, split, and export timing match identically (Audit E09).
 */
@OptIn(UnstableApi::class)
class VyomynSpeedProvider(
    private val clipSourceDurationUs: Long,
    private val constantSpeed: Float,
    rampPoints: List<SpeedRampPoint>
) : SpeedProvider {

    private val normalizedRamp = TimelineTimeMap.normalizeRamp(rampPoints)

    override fun getSpeed(timeUs: Long): Float {
        if (normalizedRamp.size < 2) return constantSpeed.coerceIn(0.25f, 4.0f)
        val u = (timeUs.toDouble() / clipSourceDurationUs.coerceAtLeast(1L).toDouble()).coerceIn(0.0, 1.0)
        return TimelineTimeMap.speedAtNormalizedSource(u, constantSpeed, normalizedRamp).toFloat()
    }

    override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
        if (normalizedRamp.size < 2) return C.TIME_UNSET
        val stepUs = (clipSourceDurationUs / 32L).coerceAtLeast(33_333L)
        val next = timeUs + stepUs
        return if (next >= clipSourceDurationUs) C.TIME_UNSET else next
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
 * Bounded, validated .cube 3D LUT parser + built-in Obsidian/Esports 3D LUT generator
 * supporting intensity blending and rejecting malformed or oversized LUT files (Audit E23).
 */
object VyomynLutFactory {

    private const val MAX_CUBE_FILE_BYTES = 12L * 1024L * 1024L
    private const val MIN_CUBE_SIZE = 2
    private const val MAX_CUBE_SIZE = 65

    data class LutPreset(val id: String, val name: String)
    data class CubeLutInfo(val size: Int, val entryCount: Int)

    val builtInPresets = listOf(
        LutPreset("obsidian_cinema", "Obsidian Cinema"),
        LutPreset("amber_esports", "Amber Esports"),
        LutPreset("stealth_matte", "Stealth Matte"),
        LutPreset("frost_tactical", "Frost Tactical")
    )

    @OptIn(UnstableApi::class)
    fun createSingleColorLut(
        presetId: String?,
        customCubeFilePath: String?,
        intensity: Float = 1f
    ): SingleColorLut? {
        val clampedIntensity = intensity.coerceIn(0f, 1f)
        if (!customCubeFilePath.isNullOrBlank()) {
            parseCubeFile(File(customCubeFilePath), clampedIntensity)?.let { cube ->
                return runCatching { SingleColorLut.createFromCube(cube) }.getOrNull()
            }
            return null
        }
        if (presetId != null) {
            val cube = generatePresetCube(presetId, size = 17, intensity = clampedIntensity)
            return runCatching { SingleColorLut.createFromCube(cube) }.getOrNull()
        }
        return null
    }

    /**
     * Validates a .cube 3D LUT file strictly at import and preflight time (Audit E23):
     * verifies size bounds (2..65), finite RGB values, DOMAIN_MIN/DOMAIN_MAX sanity,
     * and exact `size^3` entry count.
     */
    fun validateCubeFile(file: File): Result<CubeLutInfo> = runCatching {
        require(file.exists() && file.canRead()) { "LUT file does not exist or cannot be read." }
        require(file.length() in 1L..MAX_CUBE_FILE_BYTES) { "LUT file exceeds safe 12 MB limit or is empty." }

        var size = 0
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var count = 0

        file.bufferedReader().useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("TITLE")) continue
                when {
                    line.startsWith("LUT_3D_SIZE") -> {
                        size = line.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull()
                            ?: throw IllegalArgumentException("Invalid LUT_3D_SIZE header.")
                        require(size in MIN_CUBE_SIZE..MAX_CUBE_SIZE) {
                            "LUT_3D_SIZE ($size) must be between $MIN_CUBE_SIZE and $MAX_CUBE_SIZE."
                        }
                    }
                    line.startsWith("DOMAIN_MIN") -> {
                        val p = line.split(Regex("\\s+"))
                        require(p.size >= 4) { "Invalid DOMAIN_MIN header." }
                        domainMin = floatArrayOf(p[1].toFloat(), p[2].toFloat(), p[3].toFloat())
                    }
                    line.startsWith("DOMAIN_MAX") -> {
                        val p = line.split(Regex("\\s+"))
                        require(p.size >= 4) { "Invalid DOMAIN_MAX header." }
                        domainMax = floatArrayOf(p[1].toFloat(), p[2].toFloat(), p[3].toFloat())
                    }
                    else -> {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size == 3) {
                            val r = parts[0].toFloatOrNull()
                            val g = parts[1].toFloatOrNull()
                            val b = parts[2].toFloatOrNull()
                            if (r == null || g == null || b == null || !r.isFinite() || !g.isFinite() || !b.isFinite()) {
                                throw IllegalArgumentException("LUT contains non-finite numeric entry.")
                            }
                            count++
                            val limit = if (size > 0) size * size * size else MAX_CUBE_SIZE * MAX_CUBE_SIZE * MAX_CUBE_SIZE
                            require(count <= limit) { "LUT contains more RGB entries than LUT_3D_SIZE^3." }
                        }
                    }
                }
            }
        }
        require(size in MIN_CUBE_SIZE..MAX_CUBE_SIZE) { "Missing LUT_3D_SIZE header in .cube file." }
        for (i in 0..2) {
            require(domainMin[i].isFinite() && domainMax[i].isFinite() && domainMax[i] > domainMin[i]) {
                "Invalid DOMAIN_MIN / DOMAIN_MAX bounds in .cube file."
            }
        }
        val expected = size * size * size
        require(count == expected) { "Expected $expected RGB entries for size $size, found $count." }
        CubeLutInfo(size = size, entryCount = count)
    }

    fun parseCubeFile(file: File, intensity: Float = 1f): Array<Array<IntArray>>? {
        val info = validateCubeFile(file).getOrNull() ?: return null
        return runCatching {
            val size = info.size
            val maxIdx = (size - 1).toFloat()
            val blend = intensity.coerceIn(0f, 1f)
            val triples = ArrayList<Triple<Float, Float, Float>>(info.entryCount)
            file.forEachLine { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("TITLE") ||
                    line.startsWith("LUT_") || line.startsWith("DOMAIN_")
                ) return@forEachLine
                val parts = line.split(Regex("\\s+"))
                if (parts.size == 3) {
                    val r = parts[0].toFloat().coerceIn(0f, 1f)
                    val g = parts[1].toFloat().coerceIn(0f, 1f)
                    val b = parts[2].toFloat().coerceIn(0f, 1f)
                    triples.add(Triple(r, g, b))
                }
            }
            if (triples.size != size * size * size) return null
            val cube = Array(size) { Array(size) { IntArray(size) } }
            var idx = 0
            for (b in 0 until size) {
                for (g in 0 until size) {
                    for (r in 0 until size) {
                        val (rr, gg, bb) = triples[idx++]
                        val idR = r / maxIdx
                        val idG = g / maxIdx
                        val idB = b / maxIdx
                        cube[r][g][b] = packRgb(
                            idR + (rr - idR) * blend,
                            idG + (gg - idG) * blend,
                            idB + (bb - idB) * blend
                        )
                    }
                }
            }
            cube
        }.getOrNull()
    }

    private fun generatePresetCube(presetId: String, size: Int, intensity: Float): Array<Array<IntArray>> {
        val cube = Array(size) { Array(size) { IntArray(size) } }
        val maxIdx = (size - 1).toFloat()
        val blend = intensity.coerceIn(0f, 1f)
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
                    cube[r][g][b] = packRgb(
                        rf + (or - rf) * blend,
                        gf + (og - gf) * blend,
                        bf + (ob - bf) * blend
                    )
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
 * Timed & animated Canvas-backed TextOverlay supporting exact [startUs..endUs] intervals,
 * custom imported TTF/OTF fonts, and Fade / Slide Up / Pop / Typewriter animations (Audit E24).
 */
@OptIn(UnstableApi::class)
class VyomynTimedTextOverlay(
    private val context: Context?,
    private val item: TextOverlayItem
) : BitmapOverlay() {

    private val emptyBitmap: Bitmap by lazy {
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }
    }

    private val typeface: Typeface by lazy { resolveTypeface(context, item) }
    private var cachedCharCount: Int = -1
    private var cachedBitmap: Bitmap? = null

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        if (presentationTimeUs < item.startUs || presentationTimeUs > item.endUs) {
            return emptyBitmap
        }
        val visibleChars = if (item.animation == TextAnimationType.TYPEWRITER) {
            val animSpan = (item.durationUs * 0.65).toLong().coerceAtLeast(300_000L)
            val progress = ((presentationTimeUs - item.startUs).toFloat() / animSpan.toFloat()).coerceIn(0f, 1f)
            (item.text.length * progress).toInt().coerceIn(1, item.text.length.coerceAtLeast(1))
        } else {
            item.text.length
        }

        val existing = cachedBitmap
        if (existing != null && !existing.isRecycled && cachedCharCount == visibleChars) {
            return existing
        }

        val visibleText = item.text.take(visibleChars).ifEmpty { " " }
        val bmp = renderTextBitmap(visibleText, item, typeface)
        cachedBitmap = bmp
        cachedCharCount = visibleChars
        return bmp
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val inWindow = presentationTimeUs in item.startUs..item.endUs
        if (!inWindow) {
            return OverlaySettings.Builder().setAlphaScale(0f).build()
        }

        val elapsed = (presentationTimeUs - item.startUs).coerceAtLeast(0L)
        val remaining = (item.endUs - presentationTimeUs).coerceAtLeast(0L)
        val animDur = minOf(400_000L, item.durationUs / 3L).coerceAtLeast(100_000L)

        var alpha = item.transform.opacity.coerceIn(0f, 1f)
        var anchorX = item.transform.positionX.coerceIn(-0.92f, 0.92f)
        var anchorY = (-item.transform.positionY).coerceIn(-0.92f, 0.92f)
        var scale = item.transform.scale.coerceIn(0.2f, 3.0f)

        when (item.animation) {
            TextAnimationType.FADE -> {
                val fadeIn = (elapsed.toFloat() / animDur.toFloat()).coerceIn(0f, 1f)
                val fadeOut = (remaining.toFloat() / animDur.toFloat()).coerceIn(0f, 1f)
                alpha *= minOf(fadeIn, fadeOut)
            }
            TextAnimationType.SLIDE_UP -> {
                val t = (elapsed.toFloat() / animDur.toFloat()).coerceIn(0f, 1f)
                val ease = 1f - (1f - t) * (1f - t)
                anchorY -= (1f - ease) * 0.25f
                alpha *= t
            }
            TextAnimationType.POP -> {
                val t = (elapsed.toFloat() / animDur.toFloat()).coerceIn(0f, 1f)
                val popScale = if (t < 0.7f) {
                    0.55f + (t / 0.7f) * 0.55f
                } else {
                    1.10f - ((t - 0.7f) / 0.3f) * 0.10f
                }
                scale *= popScale
            }
            TextAnimationType.TYPEWRITER, TextAnimationType.NONE -> Unit
        }

        return OverlaySettings.Builder()
            .setAlphaScale(alpha.coerceIn(0f, 1f))
            .setBackgroundFrameAnchor(anchorX, anchorY)
            .setScale(scale, scale)
            .setRotationDegrees(item.transform.rotationDegrees)
            .build()
    }

    companion object {
        private fun resolveTypeface(context: Context?, item: TextOverlayItem): Typeface {
            if (!item.customFontPath.isNullOrBlank()) {
                val f = File(item.customFontPath)
                if (f.exists() && f.canRead()) {
                    runCatching { Typeface.createFromFile(f) }.getOrNull()?.let { return it }
                }
            }
            return when (item.fontFamilyId) {
                "serif" -> Typeface.SERIF
                "monospace" -> Typeface.MONOSPACE
                "sans_bold" -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                else -> {
                    context?.let {
                        runCatching { ResourcesCompat.getFont(it, R.font.space_grotesk) }.getOrNull()
                    } ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
            }
        }

        private fun renderTextBitmap(text: String, item: TextOverlayItem, tf: Typeface): Bitmap {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = tf
                textSize = (item.fontSizeSp * 2.4f).coerceIn(28f, 180f)
                color = item.colorArgb.toInt()
                setShadowLayer(6f, 0f, 2f, Color.argb(180, 0, 0, 0))
            }
            val lines = text.split('\n').ifEmpty { listOf(" ") }
            val fm = paint.fontMetrics
            val lineHeight = (fm.descent - fm.ascent + 12f).coerceAtLeast(36f)
            val maxLineWidth = lines.maxOfOrNull { paint.measureText(it) }?.coerceAtLeast(32f) ?: 64f
            val padX = 28
            val padY = 18
            val bmpW = (maxLineWidth + padX * 2).toInt().coerceIn(64, 1920)
            val bmpH = (lineHeight * lines.size + padY * 2).toInt().coerceIn(48, 1080)

            val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            if (item.backgroundArgb != 0L) {
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = item.backgroundArgb.toInt()
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(RectF(0f, 0f, bmpW.toFloat(), bmpH.toFloat()), 16f, 16f, bgPaint)
            }
            var y = padY - fm.ascent
            for (line in lines) {
                val x = (bmpW - paint.measureText(line)) * 0.5f
                canvas.drawText(line, x, y, paint)
                y += lineHeight
            }
            return bmp
        }
    }
}

/**
 * Timed Image / PiP Overlay supporting exact [startUs..endUs] visibility windows,
 * optional shape masking, and full-HD bounded decoding (Audit E25).
 */
@OptIn(UnstableApi::class)
class VyomynTimedBitmapOverlay(
    private val bitmap: Bitmap,
    private val item: ImageOverlayItem
) : BitmapOverlay() {

    private val emptyBitmap: Bitmap by lazy {
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.TRANSPARENT) }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        return if (presentationTimeUs in item.startUs..item.endUs) bitmap else emptyBitmap
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        if (presentationTimeUs !in item.startUs..item.endUs) {
            return OverlaySettings.Builder().setAlphaScale(0f).build()
        }
        return OverlaySettings.Builder()
            .setAlphaScale(item.transform.opacity.coerceIn(0f, 1f))
            .setBackgroundFrameAnchor(
                item.transform.positionX.coerceIn(-0.92f, 0.92f),
                (-item.transform.positionY).coerceIn(-0.92f, 0.92f)
            )
            .setScale(
                item.transform.scale.coerceIn(0.1f, 2.5f),
                item.transform.scale.coerceIn(0.1f, 2.5f)
            )
            .setRotationDegrees(item.transform.rotationDegrees)
            .build()
    }
}

/**
 * Builds Media3 OverlayEffect for Titles, Manual Captions, Watermarks, and Image/PiP overlays
 * with unified z-order sorting across text and image layers (Audit E24, E25).
 */
@OptIn(UnstableApi::class)
object VyomynOverlayFactory {

    private sealed class OrderedLayer(val zOrder: Int) {
        class TextLayer(val item: TextOverlayItem) : OrderedLayer(item.zOrder)
        class ImageLayer(val item: ImageOverlayItem) : OrderedLayer(item.zOrder)
    }

    fun buildOverlayEffect(
        context: Context? = null,
        textOverlays: List<TextOverlayItem>,
        imageOverlays: List<ImageOverlayItem>,
        assetsById: Map<String, MediaAssetRef>
    ): OverlayEffect? {
        val combined = buildList {
            textOverlays.forEach { add(OrderedLayer.TextLayer(it)) }
            imageOverlays.forEach { add(OrderedLayer.ImageLayer(it)) }
        }.sortedBy { it.zOrder }

        // OverlayEffect retains decoded images for the whole composition.
        val bitmapBudget = minOf(32L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)
        var retainedBytes = 0L
        val overlays = ArrayList<TextureOverlay>()
        for (layer in combined) {
            when (layer) {
                is OrderedLayer.TextLayer -> {
                    overlays.add(VyomynTimedTextOverlay(context, layer.item))
                }
                is OrderedLayer.ImageLayer -> {
                    val asset = assetsById[layer.item.assetId] ?: continue
                    val path = asset.managedCopyPath ?: continue
                    val rawBmp = decodeBoundedOverlayBitmap(path, maxEdge = 1280) ?: continue
                    val finalBmp = applyMaskToOverlayBitmap(rawBmp, layer.item.mask)
                    if (rawBmp !== finalBmp) rawBmp.recycle()
                    retainedBytes += finalBmp.allocationByteCount
                    check(retainedBytes <= bitmapBudget) { "Image overlays exceed the safe export memory budget." }
                    overlays.add(VyomynTimedBitmapOverlay(finalBmp, layer.item))
                }
            }
        }
        return if (overlays.isEmpty()) null else OverlayEffect(overlays)
    }

    private fun decodeBoundedOverlayBitmap(path: String, maxEdge: Int): Bitmap? {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            var sample = 1
            while ((opts.outWidth / sample) > maxEdge || (opts.outHeight / sample) > maxEdge) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    private fun applyMaskToOverlayBitmap(src: Bitmap, mask: MaskConfig): Bitmap {
        if (mask.shape == MaskShape.NONE) return src
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val path = Path()
        val cx = mask.centerX * w
        val cy = mask.centerY * h
        val rw = (mask.width * w) * 0.5f
        val rh = (mask.height * h) * 0.5f
        when (mask.shape) {
            MaskShape.RECTANGLE -> path.addRect(cx - rw, cy - rh, cx + rw, cy + rh, Path.Direction.CW)
            MaskShape.CIRCLE -> path.addOval(RectF(cx - rw, cy - rh, cx + rw, cy + rh), Path.Direction.CW)
            MaskShape.LINEAR_SPLIT -> path.addRect(0f, 0f, cx, h.toFloat(), Path.Direction.CW)
            MaskShape.NONE -> Unit
        }
        if (mask.inverted) {
            val inv = Path().apply {
                addRect(0f, 0f, w.toFloat(), h.toFloat(), Path.Direction.CW)
                op(path, Path.Op.DIFFERENCE)
            }
            canvas.clipPath(inv)
        } else {
            canvas.clipPath(path)
        }
        canvas.drawBitmap(src, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
        })
        return out
    }
}
