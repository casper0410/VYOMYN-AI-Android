package com.vyomyn.ai.media.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.media.export.ExportCancellationToken
import java.io.File
import java.nio.ByteOrder

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VyomynMultiTrackAudioMixer {
    fun mixProjectAudioClipsToWav(
        context: Context,
        doc: ProjectDocument,
        outputWavFile: File,
        cancellationToken: ExportCancellationToken? = null,
        effect: (androidx.media3.common.Effect) -> Unit = {}
    ): Result<File?> = runCatching {
        if (MontageAudio.active(doc)) {
            return@runCatching MontageAudio.render(context, doc, outputWavFile,effect) {
                if (cancellationToken?.isCancelled == true) throw InterruptedException("Audio mix cancelled")
            }
        }
        val clips = doc.audioClips.filterNot { it.muted }
        if (clips.isEmpty()) return@runCatching null
        val assets = doc.assets.associateBy { it.id }
        fun checkpoint() {
            if (cancellationToken?.isCancelled == true) throw InterruptedException("Audio mix cancelled")
        }
        StreamingPcm.render(outputWavFile, doc.totalDurationUs, ::checkpoint) { mixer ->
            for (clip in clips) {
                checkpoint()
                val asset = checkNotNull(assets[clip.assetId]) { "Missing audio asset" }
                decode(context, asset, clip, mixer, ::checkpoint)
            }
        }
        outputWavFile
    }

    /** One decoder after Transformer releases the encoder. Meter the actual AAC
     * output independently of the PCM writer, including silent and final blocks. */
    internal class Peak {
        private val channels = DoubleArray(2)
        private var rails = 0L
        private var frames = 0L
        fun accept(pcm: java.nio.ByteBuffer, floating: Boolean) {
            require(pcm.remaining() % (if (floating) 8 else 4) == 0)
            while (pcm.hasRemaining()) {
                for (ch in 0..1) {
                    val x = if (floating) pcm.float.toDouble() else pcm.short / 32768.0
                    require(x.isFinite())
                    if (x >= 32767.0/32768 || x <= -1.0) rails++
                    channels[ch] = maxOf(channels[ch], kotlin.math.abs(x))
                }
                frames++
            }
        }
        fun summary(): String {
            require(frames > 0) { "No decoded AAC samples" }
            return "Decoded stereo peak %.3f / %.3f · %d full-scale samples".format(channels[0],channels[1],rails)
        }
    }

    internal fun inspectAac(context: Context, file: File, token: ExportCancellationToken): String {
        val asset = MediaAssetRef(uriString = Uri.fromFile(file).toString(), managedCopyPath = file.absolutePath,
            displayName = "Output", kind = com.vyomyn.ai.domain.model.MediaAssetKind.VIDEO)
        val meter = Peak()
        decode(context,asset,AudioClip(assetId = asset.id,label = "AAC",sourceEndUs = Long.MAX_VALUE),null,
            { check(!token.isCancelled) },meter)
        return meter.summary()
    }

    /** Inspect borrowed decoder PCM in the original presentation clock. */
    internal fun interface PcmObserver {
        fun accept(pcm: java.nio.ByteBuffer, ptsUs: Long, rate: Int, channels: Int, floating: Boolean)
    }

    internal fun decode(
        context: Context, asset: MediaAssetRef, clip: AudioClip,
        mixer: StreamingPcm?, checkpoint: () -> Unit, meter: Peak? = null, observer: PcmObserver? = null,
        outputWindow: StreamingPcm.FrameWindow? = null
    ) {
        val extractor = MediaExtractor()
        try {
            if (!asset.managedCopyPath.isNullOrBlank()) {
                extractor.setDataSource(asset.managedCopyPath)
            } else {
                extractor.setDataSource(context, Uri.parse(asset.uriString), null)
            }
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio stream in ${asset.displayName}")
            val format = extractor.getTrackFormat(index)
            extractor.selectTrack(index)
            if (clip.sourceStartUs > 0) extractor.seekTo(clip.sourceStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                drain(codec, extractor, clip, mixer, checkpoint, meter, observer, outputWindow)
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun drain(
        codec: MediaCodec, extractor: MediaExtractor, clip: AudioClip,
        mixer: StreamingPcm?, checkpoint: () -> Unit, meter: Peak? = null, observer: PcmObserver? = null, outputWindow: StreamingPcm.FrameWindow? = null
    ) {
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var track: StreamingPcm.Track? = null
        var configured = false
        var floating = false
        var rate = 0
        var channels = 0
        var idleSince = System.nanoTime()
        while (true) {
            checkpoint()
            check(System.nanoTime() - idleSince < 15_000_000_000L) { "Audio decoder stalled" }
            if (!inputDone) {
                val input = codec.dequeueInputBuffer(5_000L)
                if (input >= 0) {
                    val pts = extractor.sampleTime
                    val size = if (pts < 0 || pts >= clip.sourceEndUs) -1
                        else extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                    if (size < 0) {
                        codec.queueInputBuffer(input, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(input, 0, size, pts, 0)
                        extractor.advance()
                    }
                    idleSince = System.nanoTime()
                }
            }
            val output = codec.dequeueOutputBuffer(info, 5_000L)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && configured) {
                error("Audio format changed during decode. Stopping to preserve sync.")
            }
            if (output < 0) continue
            idleSince = System.nanoTime()
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    if (!configured) {
                        configured = true
                        val fmt = codec.getOutputFormat(output)
                        val encoding = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        floating = encoding == AudioFormat.ENCODING_PCM_FLOAT
                        check(floating || encoding == AudioFormat.ENCODING_PCM_16BIT) { "Unsupported decoder PCM encoding" }
                        rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (meter != null) require(channels == 2)
                        else if (observer == null) track = requireNotNull(mixer).Track(
                            rate, channels,
                            clip.sourceStartUs, clip.sourceEndUs - clip.sourceStartUs, clip.timelineStartUs,
                            clip.volume, clip.fadeInUs, clip.fadeOutUs, outputWindow
                        )
                    }
                    val pcm = checkNotNull(codec.getOutputBuffer(output)).order(ByteOrder.nativeOrder())
                    pcm.limit(info.offset + info.size)
                    pcm.position(info.offset)
                    when {
                        observer != null -> observer.accept(pcm, info.presentationTimeUs, rate, channels, floating)
                        meter != null -> meter.accept(pcm, floating)
                        else -> checkNotNull(track).accept(pcm, info.presentationTimeUs, floating)
                    }
                }
            } finally {
                codec.releaseOutputBuffer(output, false)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        if (meter == null && observer == null) checkNotNull(track) { "No decoded audio" }.finish()
    }
}
