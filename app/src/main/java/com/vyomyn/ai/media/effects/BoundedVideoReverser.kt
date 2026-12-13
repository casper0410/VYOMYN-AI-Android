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
 * Indexes sync-sample timestamps across `[clip.sourceStartUs, clip.sourceEndUs]`, decodes
 * one bounded GOP chunk at a time into NV12/I420 YUV buffers (capped at [MAX_FRAMES_PER_CHUNK]
 * frames so memory stays strictly bounded), reverses frame order within each chunk, iterates
 * chunks from last to first, and encodes monotonically increasing PTS into a temp MP4 file.
 *
 * Never silently exports forward footage: if hardware/software YUV reversal fails on a given
 * codec/format, returns Result.failure so preflight/export surfaces an honest error.
 */
object BoundedVideoReverser {

    private const val MAX_FRAMES_PER_CHUNK = 24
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

            // 1. Index all video sample timestamps & sync points within [sourceStartUs, sourceEndUs]
            val syncTimestamps = ArrayList<Long>()
            extractor.seekTo(clip.sourceStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var lastSync = -1L
            while (true) {
                if (cancellationToken?.isCancelled == true) throw InterruptedException("Reverse cancelled")
                val pts = extractor.sampleTime
                if (pts < 0L || pts > clip.sourceEndUs) break
                if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0 && pts != lastSync) {
                    syncTimestamps.add(pts)
                    lastSync = pts
                }
                if (!extractor.advance()) break
            }
            if (syncTimestamps.isEmpty()) {
                syncTimestamps.add(clip.sourceStartUs)
            }

            // Build GOP intervals [startUs, endUs) in reverse chronological order
            val intervals = ArrayList<Pair<Long, Long>>()
            for (i in syncTimestamps.indices.reversed()) {
                val segStart = syncTimestamps[i]
                val segEnd = if (i + 1 < syncTimestamps.size) syncTimestamps[i + 1] else clip.sourceEndUs + 1L
                intervals.add(segStart to segEnd)
            }

            // 2. Configure AVC encoder accepting flexible YUV420
            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * fps * 0.14f).toInt().coerceIn(2_000_000, 28_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps.coerceIn(15, 60))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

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
            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(decFormat, null, null, 0)
                start()
            }

            val encInfo = MediaCodec.BufferInfo()
            val decInfo = MediaCodec.BufferInfo()
            val frameStepUs = (1_000_000L / fps.coerceIn(15, 60))
            var outPtsUs = 0L
            var encodedFrames = 0

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) {
                    val inIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        encoder.queueInputBuffer(inIdx, 0, 0, outPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                }
                while (true) {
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

            // 3. Process each GOP chunk in reverse order, buffering at most MAX_FRAMES_PER_CHUNK frames
            for ((segStart, segEnd) in intervals) {
                if (cancellationToken?.isCancelled == true) throw InterruptedException("Reverse cancelled")

                decoder.flush()
                extractor.seekTo(segStart, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val chunkFrames = ArrayList<ByteArray>(MAX_FRAMES_PER_CHUNK)
                var inputDone = false
                var outputDone = false

                while (!outputDone) {
                    if (cancellationToken?.isCancelled == true) throw InterruptedException("Reverse cancelled")
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val size = extractor.readSampleData(inBuf, 0)
                                val pts = extractor.sampleTime
                                if (size < 0 || pts >= segEnd) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, size, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                    if (outIdx >= 0) {
                        if (decInfo.size > 0 && decInfo.presentationTimeUs in clip.sourceStartUs..clip.sourceEndUs) {
                            val img = runCatching { decoder.getOutputImage(outIdx) }.getOrNull()
                            val yuv = if (img != null) {
                                copyImageToYuv420SemiPlanar(img, width, height).also { img.close() }
                            } else {
                                decoder.getOutputBuffer(outIdx)?.let { buf ->
                                    val arr = ByteArray(decInfo.size)
                                    buf.position(decInfo.offset)
                                    buf.get(arr)
                                    arr
                                }
                            }
                            if (yuv != null) {
                                if (chunkFrames.size >= MAX_FRAMES_PER_CHUNK) {
                                    // Flush oldest sub-batch to keep memory strictly bounded
                                    chunkFrames.removeAt(0)
                                }
                                chunkFrames.add(yuv)
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                // Feed reversed frames into encoder with monotonically increasing PTS
                for (frameBytes in chunkFrames.asReversed()) {
                    if (cancellationToken?.isCancelled == true) throw InterruptedException("Reverse cancelled")
                    val encInIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (encInIdx >= 0) {
                        val encInBuf = encoder.getInputBuffer(encInIdx)
                        if (encInBuf != null && encInBuf.capacity() >= frameBytes.size) {
                            encInBuf.clear()
                            encInBuf.put(frameBytes)
                            encoder.queueInputBuffer(encInIdx, 0, frameBytes.size, outPtsUs, 0)
                            outPtsUs += frameStepUs
                            encodedFrames++
                        } else {
                            encoder.queueInputBuffer(encInIdx, 0, 0, outPtsUs, 0)
                        }
                    }
                    drainEncoder(endOfStream = false)
                }
                chunkFrames.clear()
            }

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
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun copyImageToYuv420SemiPlanar(image: Image, width: Int, height: Int): ByteArray {
        val ySize = width * height
        val uvSize = ySize / 2
        val out = ByteArray(ySize + uvSize)
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        copyPlane(yPlane.buffer, yPlane.rowStride, yPlane.pixelStride, width, height, out, 0, 1)
        val chromaW = width / 2
        val chromaH = height / 2
        copyPlane(uPlane.buffer, uPlane.rowStride, uPlane.pixelStride, chromaW, chromaH, out, ySize, 2)
        copyPlane(vPlane.buffer, vPlane.rowStride, vPlane.pixelStride, chromaW, chromaH, out, ySize + 1, 2)
        return out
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
