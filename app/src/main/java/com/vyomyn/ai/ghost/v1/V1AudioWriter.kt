package com.vyomyn.ai.ghost.v1

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.util.Log
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.abs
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
    private const val AAC_BLOCK = 1024L // AAC-LC access unit, not a fixed codec delay.
    private const val MAX_PRIMING_BLOCKS = 8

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
            val encoder = requireNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(aacFormat()))
            val priming = calibrate(context, destination.parentFile ?: error("Missing output directory"), encoder, check)
            repeat(3) {
                check()
                destination.delete()
                encode(pcm, destination, gain, encoder, priming, check)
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

    private fun aacFormat() = MediaFormat.createAudioFormat(AAC, RATE, 2).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
    }

    /** Calibrate this exact encoder with a bounded nonperiodic stereo signal.
     * Reject unsupported fractional-block delays instead of silently shifting gameplay.
     * Also validate the compensated beginning, middle and tail before encoding user PCM.
     */
    private fun calibrate(context: Context, directory: File, encoder: String, check: () -> Unit): Int {
        val raw = File.createTempFile("aac-probe-", ".f32", directory)
        val encoded = File.createTempFile("aac-probe-", ".m4a", directory)
        val corrected = File.createTempFile("aac-check-", ".m4a", directory)
        try {
            val size = 17040
            val expected = FloatArray(size)
            val starts = intArrayOf(0, 7168, size - 2048)
            for ((band, start) in starts.withIndex()) {
                for (i in 0 until 2048) {
                    val envelope = minOf(1.0, i / 64.0, (2047 - i) / 64.0)
                    val phase = 2 * PI * ((320.0 + band * 170) * i / RATE + 1900.0 * i * i / (2048.0 * RATE))
                    expected[start + i] = (.35 * envelope * sin(phase)).toFloat()
                }
            }
            V1FloatPcm(raw, true).use { file ->
                var at = 0
                while (at < size) {
                    check()
                    val count = minOf(8192, size - at)
                    val stereo = FloatArray(count * 2) { expected[at + it / 2] }
                    file.write(at.toLong(), count, stereo)
                    at += count
                }
            }
            encoded.delete()
            encode(raw, encoded, 1.0, encoder, null, check)
            val decoded = probePcm(context, encoded, size + 20 * AAC_BLOCK.toInt(), check)
            fun correlation(actual: FloatArray, start: Int, delay: Int): Double {
                if (start + delay + 2048 > actual.size) return -1.0
                var dot = 0.0
                var x2 = 0.0
                var y2 = 0.0
                for (i in start until start + 2048) {
                    val x = expected[i].toDouble()
                    val y = actual[i + delay].toDouble()
                    dot += x * y
                    x2 += x * x
                    y2 += y * y
                }
                if (x2 == 0.0 || y2 == 0.0) return -1.0
                return dot / sqrt(x2 * y2)
            }
            val candidates = (0..MAX_PRIMING_BLOCKS).map { blocks ->
                blocks to starts.minOf { correlation(decoded, it, blocks * AAC_BLOCK.toInt()) }
            }.sortedByDescending { it.second }
            val best = candidates.first()
            require(best.second >= .92 && best.second - candidates[1].second >= .12) {
                "AAC priming not uniquely aligned to complete access units: $candidates"
            }
            corrected.delete()
            encode(raw, corrected, 1.0, encoder, best.first, check)
            val aligned = probePcm(context, corrected, size + (best.first + 2) * AAC_BLOCK.toInt(), check)
            val delay = best.first * AAC_BLOCK.toInt()
            require((aligned.size - delay).toLong() in size.toLong() until size.toLong() + AAC_BLOCK) {
                "AAC calibration lost source samples or added excess padding: ${aligned.size}/$size"
            }
            val scores = starts.map { correlation(aligned, it, delay) }
            require(scores.all { it >= .90 }) { "AAC compensated signal failed beginning/middle/end correlation: $scores" }
            Log.i("GhostAac", "codec=$encoder primingSamples=${best.first * AAC_BLOCK} rawCorrelation=${best.second} aligned=$scores frames=${aligned.size}/$size")
            return best.first
        } finally {
            raw.delete()
            encoded.delete()
            corrected.delete()
        }
    }

    private fun probePcm(context: Context, file: File, maxFrames: Int, check: () -> Unit): FloatArray {
        val asset = MediaAssetRef(uriString = Uri.fromFile(file).toString(), managedCopyPath = file.absolutePath,
            displayName = "AAC timing calibration", kind = MediaAssetKind.AUDIO)
        val data = FloatArray(maxFrames)
        var n = 0
        VyomynMultiTrackAudioMixer.decode(context, asset, AudioClip(assetId = asset.id, label = "AAC timing calibration",
            sourceEndUs = Long.MAX_VALUE), null, check, observer = { pcm, _, rate, channels, floating ->
            require(rate == RATE && channels == 2)
            while (pcm.hasRemaining()) {
                require(n < maxFrames) { "AAC probe exceeded bounded output" }
                val left = if (floating) pcm.float else pcm.short / 32768f
                val right = if (floating) pcm.float else pcm.short / 32768f
                require(left.isFinite() && right.isFinite())
                data[n++] = (left + right) * .5f
            }
        })
        return data.copyOf(n)
    }

    private fun encode(pcm: File, output: File, gain: Double, encoder: String, primingBlocks: Int?, check: () -> Unit) {
        val codec = MediaCodec.createByCodecName(encoder)
        try {
            codec.configure(aacFormat(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try { V1FloatPcm(pcm).use { encodeBlocks(codec, muxer, it, gain, primingBlocks, check) }; muxer.stop() }
            finally { muxer.release() }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun encodeBlocks(codec: MediaCodec, muxer: MediaMuxer, src: V1FloatPcm, gain: Double, primingBlocks: Int?, check: () -> Unit) {
        val info = MediaCodec.BufferInfo()
        val block = FloatArray(8192 * 2)
        require(src.frames > 0)
        val logicalPackets = (src.frames + AAC_BLOCK - 1) / AAC_BLOCK
        // Explicit zero input past the logical ending flushes delayed content and partial access units.
        val inputFrames = (logicalPackets + MAX_PRIMING_BLOCKS + 2) * AAC_BLOCK
        var position = 0L
        var inputEnded = false
        var muxTrack = -1
        var packets = 0L
        var written = 0L
        var previousPts: Long? = null
        var active = System.nanoTime()
        while (true) {
            check()
            require(System.nanoTime() - active < 15_000_000_000L) { "AAC encoder stalled" }
            if (!inputEnded) {
                val ix = codec.dequeueInputBuffer(4_000)
                if (ix >= 0) {
                    val input = requireNotNull(codec.getInputBuffer(ix)).order(ByteOrder.LITTLE_ENDIAN)
                    input.clear()
                    val n = minOf(inputFrames - position, 8192L, input.capacity().toLong() / 4).toInt()
                    val us = position * 1_000_000L / RATE
                    if (n == 0) {
                        require(position == inputFrames)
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
                    previousPts?.let {
                        require(abs(info.presentationTimeUs - it - AAC_BLOCK * 1_000_000L / RATE) <= 2L) {
                            "Unsupported AAC access-unit cadence: $it -> ${info.presentationTimeUs}"
                        }
                    }
                    previousPts = info.presentationTimeUs
                    if (primingBlocks == null || written < logicalPackets + primingBlocks.toLong()) {
                        val buffer = requireNotNull(codec.getOutputBuffer(ix))
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val rebased = MediaCodec.BufferInfo().apply {
                            set(info.offset, info.size, written * AAC_BLOCK * 1_000_000L / RATE,
                                info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                        }
                        muxer.writeSampleData(muxTrack, buffer, rebased)
                        written++
                    }
                    packets++
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } finally { codec.releaseOutputBuffer(ix, false) }
        }
        if (primingBlocks != null) {
            require(written == logicalPackets + primingBlocks) { "AAC encoder lost priming or logical tail: $written packets" }
            // Intermediate track retains complete AAC access units, including decoder pre-roll.
            val end = MediaCodec.BufferInfo().apply {
                set(0, 0, written * AAC_BLOCK * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            muxer.writeSampleData(muxTrack, ByteBuffer.allocateDirect(0), end)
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
                        var audioPackets = 0L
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
                                audioPackets++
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
                        val logicalPackets = (plan.audioFrames + AAC_BLOCK - 1) / AAC_BLOCK
                        val priming = audioPackets - logicalPackets
                        require(priming in 0..MAX_PRIMING_BLOCKS.toLong() && firstAudio in 0..2L) {
                            "Unexpected AAC packet coverage: $audioPackets/$logicalPackets"
                        }
                        require(abs(lastAudio - (audioPackets - 1) * AAC_BLOCK * 1_000_000L / RATE) <= 2L) {
                            "AAC endpoint drift"
                        }
                        val end = MediaCodec.BufferInfo().apply {
                            set(0, 0, audioPackets * AAC_BLOCK * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        }
                        muxer.writeSampleData(at, ByteBuffer.allocateDirect(0), end)
                        muxer.stop()
                        V1AacEditList.apply(target, priming * AAC_BLOCK, plan.audioFrames, RATE, check)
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
