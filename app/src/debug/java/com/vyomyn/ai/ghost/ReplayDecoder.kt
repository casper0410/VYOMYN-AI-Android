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
import java.nio.ByteBuffer
import kotlin.math.round

internal data class Plane(val bytes: ByteBuffer, val row: Int, val pixel: Int) {
    private val start = bytes.position()
    fun read(x: Int, y: Int) = bytes.get(start + row * y + pixel * x).toInt() and 255
}

internal class ReplayCrop(val width: Int, val height: Int, val rotation: Int) {
    private val left = round(0.9458 * 2400).toInt()
    private val top = round(0.9120 * 1080).toInt()
    private val right = round(0.9875 * 2400).toInt()
    private val bottom = round(0.9519 * 1080).toInt()
    private val rgb = ByteArray(RGB_SIZE)

    init {
        require(when (rotation) {
            0, 180 -> width == 2400 && height == 1080
            90, 270 -> width == 1080 && height == 2400
            else -> false
        }) { "Requires a 2400 × 1080 display with a supported rotation" }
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
        for (j in top until bottom) for (k in left until right) {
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
    private val checkpoint: () -> Unit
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

    private fun open(format: MediaFormat, counterLayout: Boolean): MediaCodec {
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        require(mime == MediaFormat.MIMETYPE_VIDEO_AVC || mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
            "Only AVC and HEVC replays are supported"
        }
        val sourceRotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
        require(sourceRotation in listOf(0, 90, 180, 270))
        if (counterLayout) {
            val standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD, -1)
            val range = format.getInteger(MediaFormat.KEY_COLOR_RANGE, -1)
            val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, -1)
            require(standard in listOf(MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC) &&
                range == MediaFormat.COLOR_RANGE_LIMITED && transfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO) {
                "Requires tagged limited-range BT.601 SDR gameplay"
            }
            crop = ReplayCrop(format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT), sourceRotation)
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
    fun decode(fromUs: Long = 0, throughUs: Long? = null, onFrame: (Long, () -> ByteArray) -> Unit) {
        decodeFrames(fromUs, throughUs, counterLayout = true) { time, image, _ ->
            onFrame(time) { image.read { crop.extract(it) } }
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

    private fun decodeFrames(fromUs: Long, throughUs: Long?, counterLayout: Boolean,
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
            val codec = open(extractor.getTrackFormat(track), counterLayout)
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
