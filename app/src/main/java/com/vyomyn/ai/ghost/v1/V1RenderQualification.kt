package com.vyomyn.ai.ghost.v1

import android.content.Context
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.PovRange
import com.vyomyn.ai.media.export.ExportOutputValidator
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class V1QualificationInput(
    val schema: String, val sourceSha256: String, val mode: String,
    val owned: List<V1QualificationRange>, val kills: List<V1QualificationKill>
)

@Serializable
internal data class V1QualificationRange(val startTick: Long, val endExclusiveTick: Long)

@Serializable
internal data class V1QualificationKill(val id: String, val tick: Long, val protectStart: Long, val protectEndExclusive: Long)

internal data class V1QualificationResult(
    val file: File, val video: V1VideoWriteResult, val frames: Long, val audioFrames: Long,
    val musicStatus: V1MusicStatus, val truePeak: Double, val plannedKills: Int, val clips: Int,
    val width: Int, val height: Int
)

/** Device qualification with independently supplied, source-bound anchors and ownership. */
internal class V1RenderQualification(private val context: Context, private val workspace: V1MediaWorkspace) {
    private data class SourceFormat(val width: Int, val height: Int, val durationUs: Long, val hasAudio: Boolean)

    suspend fun render(
        replay: Uri, evidence: Uri, music: Uri?, candidateMusicFrontend: Boolean = false, progress: (String, Float?) -> Unit
    ): V1QualificationResult {
        var resultFile: File? = null
        var completed = false
        try {
            val result = workspace.run(V1PlanStage.NATIVE_RENDER, 0, { fraction ->
                progress("Writing 60 FPS video", fraction.total?.let { fraction.completed.toFloat() / it })
            }) { job ->
                val spec = parse(evidence, job.checkpoint)
                val selected = MediaAssetRef(uriString = replay.toString(), displayName = "Qualification replay", kind = MediaAssetKind.VIDEO)
                progress("Checking recording identity", null)
                require(hash(replay, job.checkpoint) == spec.sourceSha256) { "Qualification timeline belongs to another recording" }
                val format = inspect(selected)
                val source = V1Source(selected.copy(hasAudio = format.hasAudio, durationUs = format.durationUs),
                    spec.sourceSha256, format.width, format.height)
                progress("Indexing source presentation times", null)
                val pts = index(source.asset, job.checkpoint)
                val mode = V1MatchMode.valueOf(spec.mode)
                val plan = V1EditPlanner.native(spec.kills.map { V1KillAnchor(it.id, it.tick, it.protectStart, it.protectEndExclusive) },
                    pts, format.durationUs, mode, spec.owned.map { PovRange(it.startTick, it.endExclusiveTick) }, job.checkpoint)
                val kills = spec.kills.associateBy(V1QualificationKill::id)
                val pins = plan.groups.flatMapIndexed { clip, group ->
                    group.span.eventIds.zip(group.killFrames) { id, index ->
                        V1FramePin(index, kills.getValue(id).tick / 6L, clip)
                    }
                }
                val schedule = V1FrameSchedule(pts, plan.spans, format.durationUs, job.checkpoint, pins)
                check(schedule.durationTicks == plan.durationTicks)
                val logicalSeconds = plan.frames / 60.0
                val bitrate = 19_000_000
                val song = music?.let { MediaAssetRef(uriString = it.toString(), displayName = "Qualification music",
                    kind = MediaAssetKind.AUDIO) }
                val songLength = song?.let { audioDuration(it) } ?: 0L
                val needed = (logicalSeconds * (2 * bitrate / 8 + 48_000 * 8 * 4)).toLong() +
                    songLength / 1_000_000 * 48_000 * 8 + 64L * 1024 * 1024
                check(job.directory.usableSpace >= needed) { "Insufficient storage for the pinned montage and audio workspace" }
                val videoFile = File(job.directory, "video.mp4")
                val encoded = V1CfrVideoWriter.write(context, source, schedule, videoFile, "video/avc", bitrate,
                    job.checkpoint, job.progress)
                progress("Decoding and fitting audio", null)
                val game = File(job.directory, "game.f32")
                V1AudioWriter.gameplay(context, source.asset, plan, game, job.checkpoint)
                var status = V1MusicStatus.GAMEPLAY_ONLY
                val fitted = song?.let {
                    val raw = File(job.directory, "source-song.f32")
                    V1AudioWriter.music(context, it.copy(durationUs = songLength), raw, job.checkpoint)
                    val output = File(job.directory, "fitted.f32")
                    val features = if (candidateMusicFrontend && V1FloatPcm(raw).use { it.frames < plan.audioFrames }) {
                        progress("Analyzing music offline (candidate frontend)", null)
                        V1MusicFrontend.analyze(raw, job.checkpoint)?.features
                    } else null
                    status = V1AudioNet.fit(raw, plan.audioFrames, output, features = features, checkpoint = job.checkpoint)
                    raw.delete()
                    output
                }
                progress("Mixing and encoding 48 kHz stereo", null)
                val mix = File(job.directory, "mixed.f32")
                V1AudioNet.mix(game, fitted, plan.audioFrames, mix, job.checkpoint)
                game.delete()
                fitted?.delete()
                val aac = File(job.directory, "audio.m4a")
                V1AudioWriter.encodeQualified(context, mix, aac, job.checkpoint)
                progress("Validating the final MP4", null)
                val muxed = File(job.directory, "combined.mp4")
                V1AudioWriter.mux(videoFile, aac, muxed, plan, job.checkpoint)
                val peak = V1AudioWriter.measure(context, muxed, job.checkpoint)
                check(peak <= V1TruePeak.LIMIT) { "Final muxed AAC exceeds −1 dBTP" }
                val validity = ExportOutputValidator.validateFile(muxed, format.width, format.height,
                    plan.frames * 1_000_000 / 60, expectAudioTrack = true)
                check(validity.isValid) { validity.errorReason ?: "MP4 validation failed" }
                progress("Rechecking recording identity", null)
                check(hash(replay, job.checkpoint) == spec.sourceSha256) { "Source changed during rendering" }
                job.checkpoint()
                // The report and preview own this temporary file until the screen is closed.
                val published = File(context.cacheDir, "ghost-v1-qualified-${UUID.randomUUID()}.mp4")
                resultFile = published
                check(muxed.renameTo(published)) { "Unable to publish the validated MP4" }
                V1QualificationResult(published, encoded, plan.frames, plan.audioFrames, status, peak, spec.kills.size,
                    plan.groups.size, format.width, format.height)
            }
            completed = true
            return result
        } finally { if (!completed) resultFile?.delete() }
    }

    private fun inspect(asset: MediaAssetRef): SourceFormat = withExtractor(asset) { extractor ->
        val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
        val video = formats.single { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        val width = video.getInteger(MediaFormat.KEY_WIDTH)
        val height = video.getInteger(MediaFormat.KEY_HEIGHT)
        val rotation = video.getInteger(MediaFormat.KEY_ROTATION, 0)
        val duration = video.getLong(MediaFormat.KEY_DURATION)
        require(rotation in setOf(0, 90, 180, 270) && duration > 0)
        SourceFormat(if (rotation % 180 == 0) width else height, if (rotation % 180 == 0) height else width,
            duration, formats.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true })
    }

    private fun index(asset: MediaAssetRef, check: () -> Unit): LongArray = withExtractor(asset) { extractor ->
        val track = (0 until extractor.trackCount).single {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        extractor.selectTrack(track)
        var times = LongArray(8192)
        var length = 0
        while (extractor.sampleTrackIndex >= 0) {
            if (length % 4096 == 0) check()
            require(length < 1_000_000) { "Qualification presentation index exceeds its allocated bound" }
            if (length == times.size) times = times.copyOf(times.size * 2)
            times[length++] = extractor.sampleTime
            extractor.advance()
        }
        require(length > 0)
        times.copyOf(length).also { it.sort() }
    }

    private fun audioDuration(asset: MediaAssetRef): Long = withExtractor(asset) { extractor ->
        (0 until extractor.trackCount).map(extractor::getTrackFormat).single {
            it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }.getLong(MediaFormat.KEY_DURATION).also { require(it > 0) }
    }

    private inline fun <T> withExtractor(asset: MediaAssetRef, action: (MediaExtractor) -> T): T {
        val extractor = openSource(context, asset)
        try { return action(extractor) } finally { extractor.release() }
    }

    private fun parse(uri: Uri, check: () -> Unit): V1QualificationInput {
        val result = open(uri).use { input ->
            val bytes = ByteArray(2 * 1024 * 1024)
            var n = 0
            while (n < bytes.size) {
                check()
                val read = input.read(bytes, n, minOf(64 * 1024, bytes.size - n))
                if (read < 0) break
                n += read
            }
            require(input.read() < 0) { "Qualification timeline exceeds two MiB" }
            Json.decodeFromString<V1QualificationInput>(bytes.decodeToString(endIndex = n))
        }
        require(result.schema == "ghost.v1.qualification/1" && result.sourceSha256.matches(sha256Pattern))
        require(result.owned.isNotEmpty() && result.kills.size in 1..4096)
        return result
    }

    private fun open(uri: Uri): InputStream {
        require(uri.scheme == "content")
        return requireNotNull(context.contentResolver.openInputStream(uri)) { "Local document unavailable" }
    }

    private fun hash(uri: Uri, check: () -> Unit): String {
        val sha = MessageDigest.getInstance("SHA-256")
        open(uri).use { stream ->
            val bytes = ByteArray(256 * 1024)
            while (true) {
                check()
                val read = stream.read(bytes)
                if (read < 0) break
                sha.update(bytes, 0, read)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }
}
