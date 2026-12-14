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

object VyomynMultiTrackAudioMixer {
    fun mixProjectAudioClipsToWav(
        context: Context,
        doc: ProjectDocument,
        outputWavFile: File,
        cancellationToken: ExportCancellationToken? = null
    ): Result<File?> = runCatching {
        if (MontageAudio.active(doc)) {
            return@runCatching MontageAudio.render(context, doc, outputWavFile) {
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

    internal fun decode(
        context: Context, asset: MediaAssetRef, clip: AudioClip,
        mixer: StreamingPcm, checkpoint: () -> Unit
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
                drain(codec, extractor, clip, mixer, checkpoint)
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
        mixer: StreamingPcm, checkpoint: () -> Unit
    ) {
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var track: StreamingPcm.Track? = null
        var floating = false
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
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && track != null) {
                error("Audio format changed during decode. Stopping to preserve sync.")
            }
            if (output < 0) continue
            idleSince = System.nanoTime()
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    if (track == null) {
                        val fmt = codec.getOutputFormat(output)
                        val encoding = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            fmt.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        floating = encoding == AudioFormat.ENCODING_PCM_FLOAT
                        check(floating || encoding == AudioFormat.ENCODING_PCM_16BIT) { "Unsupported decoder PCM encoding" }
                        track = mixer.Track(
                            fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                            clip.sourceStartUs, clip.sourceEndUs - clip.sourceStartUs, clip.timelineStartUs,
                            clip.volume, clip.fadeInUs, clip.fadeOutUs
                        )
                    }
                    val pcm = checkNotNull(codec.getOutputBuffer(output)).order(ByteOrder.nativeOrder())
                    pcm.limit(info.offset + info.size)
                    pcm.position(info.offset)
                    track.accept(pcm, info.presentationTimeUs, floating)
                }
            } finally {
                codec.releaseOutputBuffer(output, false)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        checkNotNull(track) { "No decoded audio" }.finish()
    }
}
