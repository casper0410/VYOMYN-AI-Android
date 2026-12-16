package com.vyomyn.ai.media.effects

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.VideoClip
import com.vyomyn.ai.media.export.ExportCancellationToken
import java.io.File
import java.nio.ByteBuffer

/**
 * Pure Kotlin/Android bounded GOP-window video reverser (Audit E07).
 *
 * Seek backward by GOP and keep only a byte-budgeted tail in a reusable ring.
 * Re-decode the earlier prefix when a GOP is larger than the ring.
 *
 * Never silently exports forward footage: if hardware/software YUV reversal fails on a given
 * codec/format, returns Result.failure so preflight/export surfaces an honest error.
 */
object BoundedVideoReverser {

    private const val FRAME_BUDGET = 16 * 1024 * 1024
    private const val TIMEOUT_US = 10_000L

    fun reverseClipToTempMp4(
        context: Context,
        asset: MediaAssetRef,
        clip: VideoClip,
        outputMp4File: File,
        cancellationToken: ExportCancellationToken? = null
    ): Result<File> = runCatching {
        if (cancellationToken?.isCancelled == true) throw InterruptedException("Reverse cancelled")

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var encoder: MediaCodec? = null
        var decoder: MediaCodec? = null

        try {
            if (!asset.managedCopyPath.isNullOrBlank()) {
                extractor.setDataSource(asset.managedCopyPath)
            } else {
                extractor.setDataSource(context, Uri.parse(asset.uriString), null)
            }

            var videoIdx = -1
            var videoFmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                    videoIdx = i
                    videoFmt = f
                    break
                }
            }
            if (videoIdx < 0 || videoFmt == null) {
                throw IllegalStateException("Clip '${asset.displayName}' has no video track to reverse.")
            }

            val width = videoFmt.getInteger(MediaFormat.KEY_WIDTH)
            val height = videoFmt.getInteger(MediaFormat.KEY_HEIGHT)
            val fps = if (videoFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                runCatching { videoFmt.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30)
            } else 30
            val mime = videoFmt.getString(MediaFormat.KEY_MIME) ?: MediaFormat.MIMETYPE_VIDEO_AVC

            extractor.selectTrack(videoIdx)

            require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0)
            val frameSize = Math.multiplyExact(width.toLong() * height, 3L) / 2
            require(frameSize in 1..FRAME_BUDGET.toLong()) { "Reverse frame exceeds safe YUV budget" }
            val ring = Array(minOf(24, FRAME_BUDGET / frameSize.toInt())) { ByteArray(frameSize.toInt()) }

            fun checkpoint() {
                if (cancellationToken?.isCancelled == true) throw InterruptedException("Reverse cancelled")
            }

            // 2. Configure AVC encoder accepting flexible YUV420
            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * fps * 0.14f).toInt().coerceIn(2_000_000, 28_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps.coerceIn(15, 60))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            outputMp4File.parentFile?.mkdirs()
            if (outputMp4File.exists()) outputMp4File.delete()
            muxer = MediaMuxer(outputMp4File.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxTrackIdx = -1
            var muxerStarted = false

            val decFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
                if (videoFmt.containsKey("csd-0")) setByteBuffer("csd-0", videoFmt.getByteBuffer("csd-0"))
                if (videoFmt.containsKey("csd-1")) setByteBuffer("csd-1", videoFmt.getByteBuffer("csd-1"))
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            }
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(decFormat, null, null, 0)
            decoder.start()

            val encInfo = MediaCodec.BufferInfo()
            val decInfo = MediaCodec.BufferInfo()
            val frameStepUs = (1_000_000L / fps.coerceIn(15, 60))
            var outPtsUs = 0L
            var encodedFrames = 0

            fun drainEncoder(endOfStream: Boolean) {
                val start = System.nanoTime()
                while (true) {
                    checkpoint()
                    check(System.nanoTime() - start < 15_000_000_000L) { "Reverse encoder stalled" }
                    val outIdx = encoder.dequeueOutputBuffer(encInfo, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) break
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxTrackIdx = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val encodedBuf = encoder.getOutputBuffer(outIdx)
                            if (encodedBuf != null && encInfo.size > 0 && muxerStarted && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                encodedBuf.position(encInfo.offset)
                                encodedBuf.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(muxTrackIdx, encodedBuf, encInfo)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            fun encode(frame: ByteArray?) {
                val start = System.nanoTime()
                while (true) {
                    checkpoint()
                    check(System.nanoTime() - start < 15_000_000_000L) { "No reverse encoder input buffer" }
                    val input = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (input >= 0) {
                        if (frame == null) {
                            encoder.queueInputBuffer(input, 0, 0, outPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            checkNotNull(encoder.getInputBuffer(input)).apply { clear(); put(frame) }
                            encoder.queueInputBuffer(input, 0, frame.size, outPtsUs, 0)
                            outPtsUs += frameStepUs
                            encodedFrames++
                        }
                        return
                    }
                    drainEncoder(false)
                }
            }

            var untilUs = clip.sourceEndUs
            while (untilUs > clip.sourceStartUs) {
                checkpoint()
                extractor.seekTo(untilUs - 1, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val sync = extractor.sampleTime
                check(sync in 0 until untilUs) { "Cannot locate previous video sync sample" }
                decoder.flush()
                val times = LongArray(ring.size)
                var count = 0
                var inputDone = false
                var lastProgress = System.nanoTime()
                while (true) {
                    checkpoint()
                    check(System.nanoTime() - lastProgress < 15_000_000_000L) { "Reverse decoder stalled" }
                    if (!inputDone) {
                        val input = decoder.dequeueInputBuffer(TIMEOUT_US)
                        if (input >= 0) {
                            val pts = extractor.sampleTime
                            // Feed the complete GOP, including reference frames for B pictures.
                            if (pts < 0 || (pts != sync && extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)) {
                                decoder.queueInputBuffer(input, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val size = extractor.readSampleData(checkNotNull(decoder.getInputBuffer(input)), 0)
                                check(size >= 0)
                                decoder.queueInputBuffer(input, 0, size, pts, 0)
                                extractor.advance()
                            }
                            lastProgress = System.nanoTime()
                        }
                    }
                    val index = decoder.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                    if (index < 0) continue
                    lastProgress = System.nanoTime()
                    try {
                        val pts = decInfo.presentationTimeUs
                        if (decInfo.size > 0 && pts in clip.sourceStartUs until untilUs) {
                            val slot = count % ring.size
                            val image = decoder.getOutputImage(index)
                            if (image != null) {
                                image.use { copyImageToYuv420SemiPlanar(it, width, height, ring[slot]) }
                            } else {
                                check(decInfo.size == frameSize.toInt()) { "Unexpected reverse frame layout" }
                                val buffer = checkNotNull(decoder.getOutputBuffer(index))
                                buffer.position(decInfo.offset)
                                buffer.get(ring[slot])
                            }
                            times[slot] = pts
                            count++
                        }
                    } finally {
                        decoder.releaseOutputBuffer(index, false)
                    }
                    if (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                val first = (count - ring.size).coerceAtLeast(0)
                for (i in count - 1 downTo first) {
                    encode(ring[i % ring.size])
                    drainEncoder(false)
                }
                untilUs = if (first == 0) sync else times[first % ring.size]
            }

            encode(null)
            drainEncoder(endOfStream = true)
            if (muxerStarted) {
                muxer.stop()
            }
            if (encodedFrames == 0 || !outputMp4File.exists() || outputMp4File.length() <= 1024L) {
                throw IllegalStateException("Hardware/software YUV reversal produced no playable video frames.")
            }
            outputMp4File
        } catch (t: Throwable) {
            runCatching { outputMp4File.delete() }
            throw t
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun copyImageToYuv420SemiPlanar(image: Image, width: Int, height: Int, out: ByteArray) {
        val ySize = width * height
        val uvSize = ySize / 2
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        copyPlane(yPlane.buffer, yPlane.rowStride, yPlane.pixelStride, width, height, out, 0, 1)
        val chromaW = width / 2
        val chromaH = height / 2
        copyPlane(uPlane.buffer, uPlane.rowStride, uPlane.pixelStride, chromaW, chromaH, out, ySize, 2)
        copyPlane(vPlane.buffer, vPlane.rowStride, vPlane.pixelStride, chromaW, chromaH, out, ySize + 1, 2)
    }

    private fun copyPlane(
        src: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        width: Int,
        height: Int,
        dst: ByteArray,
        dstOffset: Int,
        dstPixelStride: Int
    ) {
        val dup = src.duplicate()
        var outPos = dstOffset
        for (row in 0 until height) {
            val rowStart = row * rowStride
            for (col in 0 until width) {
                val idx = rowStart + col * pixelStride
                if (idx < dup.limit() && outPos < dst.size) {
                    dst[outPos] = dup.get(idx)
                }
                outPos += dstPixelStride
            }
        }
    }
}
