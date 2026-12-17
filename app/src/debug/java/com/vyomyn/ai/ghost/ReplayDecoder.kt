package com.vyomyn.ai.ghost

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.REPLAY_COUNTER_FIELD
import java.nio.ByteBuffer

internal data class Plane(val bytes: ByteBuffer, val row: Int, val pixel: Int) {
    private val start = bytes.position()
    fun read(x: Int, y: Int) = bytes.get(start + row * y + pixel * x).toInt() and 255
}

internal val DEFAULT_COUNTER_REGION = REPLAY_COUNTER_FIELD

internal class ReplayCrop(
    val width: Int, val height: Int, val rotation: Int, region: HudRegion? = null,
    sampleWidth: Int = 100, sampleHeight: Int = 43
) {
    private val sideways = rotation == 90 || rotation == 270
    private val displayWidth = if (sideways) height else width
    private val displayHeight = if (sideways) width else height
    private val box = (region ?: DEFAULT_COUNTER_REGION).pixels(displayWidth, displayHeight)
    private val rgb = ByteArray(sampleWidth * sampleHeight * 3)
    private val xs = IntArray(sampleWidth) { box.left + (2 * it + 1) * box.width / (2 * sampleWidth) }
    private val ys = IntArray(sampleHeight) { box.top + (2 * it + 1) * box.height / (2 * sampleHeight) }

    init {
        require(rotation in listOf(0, 90, 180, 270))
        require(region != null || (displayWidth == 2400 && displayHeight == 1080)) {
            "Requires a 2400 × 1080 display or a calibrated HUD region."
        }
        require(box.width >= 12 && box.height >= 7) { "Select a larger counter region." }
    }

    fun extract(image: Image): ByteArray {
        require(image.format == ImageFormat.YUV_420_888)
        val rect = image.cropRect
        require(rect.width() == width && rect.height() == height) { "Decoder changed the display crop" }
        val p = image.planes.map { Plane(it.buffer, it.rowStride, it.pixelStride) }
        return extract(p[0], p[1], p[2], rect.left, rect.top)
    }

    // MediaFormat rotation is clockwise. Decode unrotated and map display pixels back to storage.
    fun extract(y: Plane, u: Plane, v: Plane, dx: Int, dy: Int): ByteArray {
        var i = 0
        for (j in ys) for (k in xs) {
            val sx = dx + when (rotation) {
                0 -> k
                90 -> j
                180 -> width - 1 - k
                else -> width - 1 - j
            }
            val sy = dy + when (rotation) {
                0 -> j
                90 -> height - 1 - k
                180 -> height - 1 - j
                else -> k
            }
            // Match the reference FFmpeg limited-range BT.601 conversion. Its SIMD
            // path truncates each signed Q13 product before summation.
            val luma = (9539 * (y.read(sx, sy) - 16)) shr 13
            val cb = u.read(sx / 2, sy / 2) - 128
            val cr = v.read(sx / 2, sy / 2) - 128
            rgb[i++] = component(luma + ((13075 * cr) shr 13))
            rgb[i++] = component(luma + ((-3209 * cb) shr 13) + ((-6660 * cr) shr 13))
            rgb[i++] = component(luma + ((16525 * cb) shr 13))
        }
        return rgb
    }

    private fun component(x: Int) = x.coerceIn(0, 255).toByte()
}

internal class ReplayDecoder(
    private val context: Context,
    private val asset: MediaAssetRef,
    private val checkpoint: () -> Unit,
    private val counterRegion: HudRegion? = null
) {
    lateinit var crop: ReplayCrop
        private set
    var durationUs = 0L
        private set
    var name = ""
        private set
    var hardware = false
        private set

    private var rotation = 0
    var colorRange = -1
        private set
    private var pov: PovGuard? = null
    private var nameRegion: HudRegion? = null
    private var nameCrop: ReplayCrop? = null

    data class Sample(val rgb: ByteArray, val owned: Boolean?)

    fun lockPov(region: HudRegion, timeUs: Long) {
        var reference: PovGuard? = null
        decodeCalibration(timeUs, minOf(asset.durationUs - 1, timeUs + 250_000), 150_000) { time, image, rotation ->
            if (time >= timeUs && reference == null) {
                val rect = image.cropRect
                val crop = ReplayCrop(rect.width(), rect.height(), rotation, region, PovGuard.W, PovGuard.H)
                reference = PovGuard(crop.extract(image))
                nameCrop = crop
            }
        }
        pov = requireNotNull(reference) { "Select a readable target-player name on the replay." }
        nameRegion = region
    }

    private fun ownership(image: Image, rotation: Int): Boolean? {
        val guard = pov ?: return null
        val rect = image.cropRect
        val current = nameCrop
        val crop = if (current == null || current.width != rect.width() || current.height != rect.height() || current.rotation != rotation)
            ReplayCrop(rect.width(), rect.height(), rotation, checkNotNull(nameRegion), PovGuard.W, PovGuard.H).also { nameCrop = it }
        else current
        return guard.matches(crop.extract(image))
    }

    private fun open(format: MediaFormat, counterLayout: Boolean, checkFixedLayout: Boolean): MediaCodec {
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        require(mime == MediaFormat.MIMETYPE_VIDEO_AVC || mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
            "Only AVC and HEVC replays are supported"
        }
        val sourceRotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
        colorRange = format.getInteger(MediaFormat.KEY_COLOR_RANGE, -1)
        require(sourceRotation in listOf(0, 90, 180, 270))
        if (counterLayout) {
            val standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD, -1)
            val range = format.getInteger(MediaFormat.KEY_COLOR_RANGE, -1)
            val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, -1)
            require(standard in listOf(MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC) &&
                range == MediaFormat.COLOR_RANGE_LIMITED && transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO) {
                "Requires tagged limited-range BT.601 SDR gameplay (standard=$standard range=$range transfer=$transfer)"
            }
            if (checkFixedLayout) {
                val width = format.getInteger(MediaFormat.KEY_WIDTH)
                val height = format.getInteger(MediaFormat.KEY_HEIGHT)
                crop = ReplayCrop(width, height, sourceRotation, counterRegion)
            }
        }
        val duration = format.getLong(MediaFormat.KEY_DURATION)
        require(duration > 0)
        if (name.isNotEmpty()) check(duration == durationUs && sourceRotation == rotation)
        durationUs = duration
        rotation = sourceRotation
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && !it.isAlias && mime in it.supportedTypes && (name.isEmpty() || it.name == name) }
            .sortedByDescending { it.isHardwareAccelerated }
        var last: Exception? = null
        for (info in codecs) {
            checkpoint()
            var codec: MediaCodec? = null
            try {
                codec = MediaCodec.createByCodecName(info.name)
                codec.configure(format, null, null, 0)
                codec.start()
                name = info.name
                hardware = info.isHardwareAccelerated
                return codec
            } catch (e: Exception) {
                codec?.release()
                last = e
            }
        }
        throw IllegalStateException("No usable flexible YUV decoder", last)
    }

    /** A cropped image is borrowed only on demand, and never escapes the output buffer lifetime. */
    fun decode(fromUs: Long = 0, throughUs: Long? = null, onFrame: (Long, () -> ByteArray) -> Unit) =
        decodeOwned(fromUs, throughUs) { time, read -> onFrame(time) { read().rgb } }

    fun decodeOwned(fromUs: Long = 0, throughUs: Long? = null,
                    onOwnership: ((Long, Boolean) -> Unit)? = null,
                    onCreative: ((Long, ByteArray) -> Unit)? = null,
                    onFrame: (Long, () -> Sample) -> Unit) {
        var nextCreativeUs = fromUs
        var creativeCrop: ReplayCrop? = null
        decodeFrames(fromUs, throughUs, counterLayout = true) { time, image, displayRotation ->
            fun sample(frame: Image, owned: Boolean?): Sample {
                if (counterRegion != null) {
                    val rect = frame.cropRect
                    if (rect.width() != crop.width || rect.height() != crop.height) {
                        crop = ReplayCrop(rect.width(), rect.height(), displayRotation, counterRegion)
                    }
                }
                return Sample(crop.extract(frame), owned)
            }
            val creativeDue = onCreative != null && time >= nextCreativeUs
            if (onOwnership == null && !creativeDue) {
                onFrame(time) { image.read { sample(it, ownership(it, displayRotation)) } }
            } else image.read {
                val owned = ownership(it, displayRotation)
                onOwnership?.invoke(time, checkNotNull(owned))
                if (creativeDue) {
                    nextCreativeUs = time + 125_000
                    if (owned != false) {
                        val rect = it.cropRect
                        val crop = creativeCrop?.takeIf { c ->
                            c.width == rect.width() && c.height == rect.height() && c.rotation == displayRotation
                        } ?: ReplayCrop(rect.width(), rect.height(), displayRotation,
                            HudRegion(.16, .20, .84, .80), 24, 14).also { c -> creativeCrop = c }
                        onCreative.invoke(time, crop.extract(it))
                    }
                }
                onFrame(time) { sample(it, owned) }
            }
        }
    }

    /** Calibration uses the scanner's color checks and borrows each sampled frame once. */
    fun decodeCalibration(fromUs: Long, throughUs: Long, sampleUs: Long, onFrame: (Long, Image, Int) -> Unit) {
        var next = fromUs
        decodeFrames(fromUs, throughUs, counterLayout = true, boundedSeek = true) { time, read, displayRotation ->
            if (time >= next) {
                next = time + sampleUs
                read.read { onFrame(time, it, displayRotation) }
            }
        }
    }

    /** V1 dual-HUD scan: native unrotated YUV, same strict color policy as CounterNet,
     * exact presentation timestamps, no implicit default counter crop or sampled seeks.
     */
    fun decodeV1Hud(fromUs: Long, throughUs: Long?, onFrame: (Long, Image, Int) -> Unit) {
        decodeFrames(fromUs,throughUs,counterLayout=true,boundedSeek=false,checkFixedLayout=false) { time,read,rotation ->
            if(time>=fromUs) read.read { onFrame(time,it,rotation) }
        }
    }

    private interface ImageReader {
        fun <T> read(consume: (Image) -> T): T
    }

    /** A frame reader owns the image only for the duration of its callback. */
    fun decodeVisual(fromUs: Long, throughUs: Long, onFrame: (Long, Image, Int) -> Unit) {
        decodeFrames(fromUs, throughUs, counterLayout = false) { time, read, displayRotation ->
            if (time >= fromUs) read.read { onFrame(time, it, displayRotation) }
        }
    }

    private fun decodeFrames(fromUs: Long, throughUs: Long?, counterLayout: Boolean, boundedSeek: Boolean = false,
                             checkFixedLayout: Boolean = !boundedSeek,
                             onFrame: (Long, ImageReader, Int) -> Unit) {
        val extractor = MediaExtractor()
        try {
            if (asset.managedCopyPath != null) extractor.setDataSource(asset.managedCopyPath)
            else extractor.setDataSource(context, Uri.parse(asset.uriString), null)
            val track = (0 until extractor.trackCount).single {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            extractor.selectTrack(track)
            if (fromUs > 0) {
                extractor.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                if (!counterLayout) require(extractor.sampleTime >= 0 && fromUs - extractor.sampleTime <= 5_000_000) {
                    "Previous video keyframe is outside the sniper decode budget"
                }
            }
            if (boundedSeek && fromUs > 0 &&
                (extractor.sampleTime < 0 || fromUs - extractor.sampleTime > 5_000_000)) return
            val codec = open(extractor.getTrackFormat(track), counterLayout, checkFixedLayout)
            try {
                pump(codec, extractor, throughUs, onFrame)
            } finally {
                try { codec.stop() } finally { codec.release() }
            }
        } finally { extractor.release() }
    }

    private fun pump(
        codec: MediaCodec, extractor: MediaExtractor, throughUs: Long?,
        frame: (Long, ImageReader, Int) -> Unit
    ) {
        val info = MediaCodec.BufferInfo()
        val pending = HashSet<Long>()
        var eof = false
        var previous = -1L
        var progressAt = System.nanoTime()
        while (true) {
            checkpoint()
            check(System.nanoTime() - progressAt < 15_000_000_000L) { "Replay decoder stalled" }
            if (!eof) {
                val i = codec.dequeueInputBuffer(2_000)
                if (i >= 0) {
                    val time = extractor.sampleTime
                    val n = extractor.readSampleData(checkNotNull(codec.getInputBuffer(i)), 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eof = true
                    } else {
                        check(time >= 0 && pending.add(time)) { "Unsupported packet PTS" }
                        codec.queueInputBuffer(i, 0, n, time, 0)
                        extractor.advance()
                    }
                }
            }
            val i = codec.dequeueOutputBuffer(info, if (eof) 10_000L else 2_000L)
            if (i < 0) continue
            progressAt = System.nanoTime()
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val time = info.presentationTimeUs
                    check(time > previous && pending.remove(time)) { "Invalid decoder presentation clock" }
                    previous = time
                    if (throughUs != null && time > throughUs) return
                    frame(time, object : ImageReader {
                        override fun <T> read(consume: (Image) -> T): T =
                            checkNotNull(codec.getOutputImage(i)) { "Decoder cannot expose YUV pixels" }.use(consume)
                    }, rotation)
                    if (time == throughUs) return
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    check(pending.isEmpty()) { "Dropped video samples" }
                    return
                }
            } finally { codec.releaseOutputBuffer(i, false) }
        }
    }
}
