package com.vyomyn.ai.media.export

import android.media.MediaExtractor
import android.media.MediaFormat
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.ghost.v1.V1EncodedCadence
import com.vyomyn.ai.ghost.v1.V1OutputClock
import com.vyomyn.ai.media.audio.pinnedMontageAudioActive
import java.io.File
import java.util.PriorityQueue
import kotlin.math.abs

/** Track samples in presentation order, tolerating bounded codec reordering.
 * Does not retain a duration-sized index or decode another video stream. */
internal class OutputPacing(private val onPts: (Long) -> Unit = {}) {
    private val pending = PriorityQueue<Long>()
    private var first = Long.MIN_VALUE
    private var last = Long.MIN_VALUE
    private var count = 0L
    private var gap = 0L
    fun accept(pts: Long) {
        pending.add(pts)
        if (pending.size > 16) drain()
    }
    private fun drain() {
        val t = pending.remove()
        if (count == 0L) first = t else {
            require(t > last) { "Duplicate or disordered output timestamps" }
            gap = maxOf(gap,t-last)
        }
        onPts(t)
        last = t
        count++
    }
    fun finish() {
        while (pending.isNotEmpty()) drain()
        require(count > 0) { "Empty output track" }
    }
    fun verify(fps: Int, audio: OutputPacing?, duration: Long): Double {
        finish()
        val frame = 1_000_000L / fps
        val actual = if (count > 1) (count-1)*1_000_000.0/(last-first) else 0.0
        require(abs(first) <= 100000 && abs(last+frame-duration) <= maxOf(100000L,3*frame)) {
            "Video timing differs from planned duration."
        }
        if (duration >= 1_000_000) require(abs(actual-fps) <= maxOf(1.0,.05*fps)) {
            "Requested $fps fps. Measured %.2f fps. Export stopped.".format(actual)
        }
        require(gap <= maxOf(120000L,4*frame)) { "Video timestamp gap of $gap µs" }
        if (audio != null) {
            audio.finish()
            require(abs(first-audio.first) <= 80000 && abs(last-audio.last) <= 100000 && audio.gap <= 80000) {
                "Audio/video timestamp gap or endpoint drift."
            }
        }
        return actual
    }

    companion object {
        fun audit(file: File, doc: ProjectDocument, token: ExportCancellationToken): String =
            audit(file, doc, token, null, pinnedMontageAudioActive(doc))

        /** Future V1 publication gate. The existing frame-drop path is not a CFR writer. */
        fun auditGhostV1(file: File, doc: ProjectDocument, token: ExportCancellationToken, requireAudio: Boolean): String {
            require(doc.exportSettings.frameRate == V1OutputClock.VIDEO_FPS)
            return audit(file, doc, token, V1EncodedCadence(doc.totalDurationUs), requireAudio)
        }

        private fun audit(file: File, doc: ProjectDocument, token: ExportCancellationToken,
                          strictCadence: V1EncodedCadence?, requireAudio: Boolean): String {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                val video = OutputPacing { strictCadence?.accept(it) }
                var audio: OutputPacing? = null
                var vi = -1
                val settings = doc.exportSettings
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        require(vi < 0 && mime == settings.codec.mimeType) {
                            "Requested ${settings.codec.mimeType}. Found $mime."
                        }
                        vi = i
                    } else if (mime.startsWith("audio/")) {
                        require(audio == null && mime == "audio/mp4a-latm") { "Unexpected audio codec or track" }
                        if (pinnedMontageAudioActive(doc)) require(fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 2 &&
                            fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 48000) { "Expected 48 kHz stereo AAC." }
                        audio = OutputPacing()
                    } else continue
                    extractor.selectTrack(i)
                }
                require(vi >= 0 && (!requireAudio || audio != null))
                while (extractor.sampleTrackIndex >= 0) {
                    check(!token.isCancelled)
                    (if (extractor.sampleTrackIndex == vi) video else requireNotNull(audio)).accept(extractor.sampleTime)
                    if (!extractor.advance()) break
                }
                val fps = video.verify(settings.frameRate,audio,doc.totalDurationUs)
                strictCadence?.finish()
                return "${settings.codec.mimeType} · %.2f fps average".format(fps)
            } finally {
                extractor.release()
            }
        }
    }
}
