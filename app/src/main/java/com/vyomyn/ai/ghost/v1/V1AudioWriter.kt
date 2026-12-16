package com.vyomyn.ai.ghost.v1

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.media.audio.StreamingPcm
import com.vyomyn.ai.media.audio.VyomynMultiTrackAudioMixer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object V1AudioWriter {
    private const val RATE = V1OutputClock.AUDIO_RATE
    private const val AAC = "audio/mp4a-latm"

    fun gameplay(context: Context, asset: MediaAssetRef, plan: V1EditPlan, destination: File, check: () -> Unit) {
        StreamingPcm.rawFrames(destination, plan.audioFrames, check) { pcm ->
            if (!asset.hasAudio) return@rawFrames
            for (group in plan.groups) {
                check()
                val first = sampleCeil(group.outputStartTick)
                val end = sampleCeil(group.outputEndTick)
                if (end <= first) continue
                val phase = first * V1OutputClock.SAMPLE_TICKS - group.outputStartTick
                val sourceStart = (group.span.start + phase + 3L) / 6L
                val sourceEnd = group.span.endExclusive / 6L
                if (sourceEnd <= sourceStart) continue
                VyomynMultiTrackAudioMixer.decode(context, asset, AudioClip(assetId = asset.id, label = "Gameplay",
                    sourceStartUs = sourceStart, sourceEndUs = sourceEnd), pcm, check,
                    outputWindow = StreamingPcm.FrameWindow(first, end - first))
            }
        }
    }

    fun music(context: Context, asset: MediaAssetRef, destination: File, check: () -> Unit) {
        require(asset.kind == MediaAssetKind.AUDIO && asset.durationUs > 0)
        StreamingPcm.rawFrames(destination, sampleCeil(V1OutputClock.usToTicks(asset.durationUs)), check) { pcm ->
            VyomynMultiTrackAudioMixer.decode(context, asset,
                AudioClip(assetId = asset.id, label = "Music", sourceEndUs = asset.durationUs), pcm, check)
        }
    }

    private fun sampleCeil(tick: Long) = (tick + V1OutputClock.SAMPLE_TICKS - 1) / V1OutputClock.SAMPLE_TICKS

    /** Prefer rejection to using an approximate peak metric. Re-encode only from the original PCM. */
    fun encodeQualified(context: Context, pcm: File, destination: File, check: () -> Unit): Double {
        var gain = 1.0
        var verified = false
        try {
            repeat(3) {
                check()
                destination.delete()
                encode(pcm, destination, gain, check)
                val peak = measure(context, destination, check)
                if (peak <= V1TruePeak.LIMIT) {
                    verified = true
                    return peak
                }
                gain *= V1TruePeak.LIMIT / peak
            }
            error("Encoded AAC exceeded −1 dBTP after bounded audio retries")
        } finally { if (!verified) destination.delete() }
    }

    internal fun measure(context: Context, file: File, check: () -> Unit): Double {
        val input = MediaAssetRef(uriString = Uri.fromFile(file).toString(), managedCopyPath = file.absolutePath,
            displayName = "Encoded AAC", kind = MediaAssetKind.AUDIO)
        val meter = V1TruePeak()
        var frames = 0L
        VyomynMultiTrackAudioMixer.decode(context, input, AudioClip(assetId = input.id, label = "Decoded AAC",
            sourceEndUs = Long.MAX_VALUE), null, check, observer = { pcm, _, rate, channels, floating ->
            require(rate == RATE && channels == 2)
            require(pcm.remaining() % (if (floating) 8 else 4) == 0)
            while (pcm.hasRemaining()) {
                if (frames % 4096L == 0L) check()
                if (floating) meter.accept(pcm.float.toDouble(), pcm.float.toDouble())
                else meter.accept(pcm.short / 32768.0, pcm.short / 32768.0)
                frames++
            }
        })
        require(frames > 0) { "AAC peak could not be measured" }
        return meter.finish()
    }

    private fun encode(pcm: File, output: File, gain: Double, check: () -> Unit) {
        val codec = MediaCodec.createEncoderByType(AAC)
        try {
            val format = MediaFormat.createAudioFormat(AAC, RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try { V1FloatPcm(pcm).use { encodeBlocks(codec, muxer, it, gain, check) }; muxer.stop() }
            finally { muxer.release() }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun encodeBlocks(codec: MediaCodec, muxer: MediaMuxer, src: V1FloatPcm, gain: Double, check: () -> Unit) {
        val info = MediaCodec.BufferInfo()
        val block = FloatArray(8192 * 2)
        var position = 0L
        var inputEnded = false
        var muxTrack = -1
        var active = System.nanoTime()
        while (true) {
            check()
            require(System.nanoTime() - active < 15_000_000_000L) { "AAC encoder stalled" }
            if (!inputEnded) {
                val ix = codec.dequeueInputBuffer(4_000)
                if (ix >= 0) {
                    val input = requireNotNull(codec.getInputBuffer(ix)).order(ByteOrder.LITTLE_ENDIAN)
                    input.clear()
                    val n = minOf(src.frames - position, 8192L, input.capacity().toLong() / 4).toInt()
                    val us = position * 1_000_000L / RATE
                    if (n == 0) {
                        check(position == src.frames)
                        codec.queueInputBuffer(ix, 0, 0, us, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    } else {
                        src.read(position, n, block)
                        for (i in 0 until n * 2) input.putShort(v1Pcm16(block[i], gain))
                        codec.queueInputBuffer(ix, 0, n * 4, us, 0)
                        position += n
                    }
                    active = System.nanoTime()
                }
            }
            val ix = codec.dequeueOutputBuffer(info, 4_000)
            if (ix == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                check(muxTrack < 0)
                muxTrack = muxer.addTrack(codec.outputFormat)
                muxer.start()
            }
            if (ix < 0) continue
            active = System.nanoTime()
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    check(muxTrack >= 0)
                    val buffer = requireNotNull(codec.getOutputBuffer(ix))
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    muxer.writeSampleData(muxTrack, buffer, info)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } finally { codec.releaseOutputBuffer(ix, false) }
        }
    }

    fun mux(video: File, audio: File, target: File, plan: V1EditPlan, check: () -> Unit) {
        require(!target.exists())
        var complete = false
        try {
            MediaExtractor().useExtractor(video, "video/") { ve, vi ->
                MediaExtractor().useExtractor(audio, "audio/") { ae, ai ->
                    val muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    try {
                        val videoFormat = ve.getTrackFormat(vi)
                        val audioFormat = ae.getTrackFormat(ai)
                        require(audioFormat.getString(MediaFormat.KEY_MIME) == AAC &&
                            audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) == RATE &&
                            audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 2)
                        val vt = muxer.addTrack(videoFormat)
                        val at = muxer.addTrack(audioFormat)
                        muxer.start()
                        val bytes = ByteBuffer.allocateDirect(4 * 1024 * 1024)
                        val buffer = MediaCodec.BufferInfo()
                        val cadence = V1EncodedCadence(plan.durationTicks / 6)
                        var firstAudio = -1L
                        var lastAudio = -1L
                        while (ve.sampleTrackIndex >= 0 || ae.sampleTrackIndex >= 0) {
                            check()
                            val isVideo = ae.sampleTrackIndex < 0 ||
                                (ve.sampleTrackIndex >= 0 && ve.sampleTime <= ae.sampleTime)
                            val source = if (isVideo) ve else ae
                            val pts = source.sampleTime
                            if (isVideo) cadence.accept(pts) else {
                                require(pts >= 0 && pts > lastAudio)
                                if (firstAudio < 0) firstAudio = pts
                                if (lastAudio >= 0) require(pts - lastAudio <= 22_000L) { "AAC presentation gap" }
                                lastAudio = pts
                            }
                            require(source.sampleSize in 1..bytes.capacity().toLong()) { "Encoded sample exceeds mux capacity" }
                            bytes.clear()
                            val length = source.readSampleData(bytes, 0)
                            require(length > 0)
                            val flags = if (source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                                MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                            buffer.set(0, length, pts, flags)
                            muxer.writeSampleData(if (isVideo) vt else at, bytes, buffer)
                            source.advance()
                        }
                        cadence.finish()
                        val logicalEnd = plan.audioFrames * 1_000_000L / RATE
                        require(firstAudio in 0..22_000L && lastAudio >= firstAudio &&
                            kotlin.math.abs(lastAudio - logicalEnd) <= 44_000L) { "AAC endpoint drift" }
                        muxer.stop()
                        complete = true
                    } finally { muxer.release() }
                }
            }
        } finally { if (!complete) target.delete() }
    }

    private inline fun <T> MediaExtractor.useExtractor(file: File, prefix: String, body: (MediaExtractor, Int) -> T): T {
        try {
            setDataSource(file.absolutePath)
            val track = (0 until trackCount).single { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true }
            selectTrack(track)
            return body(this, track)
        } finally { release() }
    }
}
