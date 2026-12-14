package com.vyomyn.ai.media.audio

import android.content.Context
import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.beat.*
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.MontagePlan
import java.io.File

internal object MontageAudio {
    fun active(doc: ProjectDocument) = doc.montagePlan?.revision == doc.revision &&
        (doc.audioClips.isNotEmpty() || doc.assets.any { it.id == doc.montagePlan?.assetId && it.hasAudio })

    fun workspace(doc: ProjectDocument): Long {
        val music = doc.assets.singleOrNull { it.id == doc.autoConfig.musicAssetId }
        val frames = StreamingPcm.framesFor(doc.totalDurationUs)
        val song = music?.let { StreamingPcm.framesFor(it.durationUs) } ?: 0L
        // Decoded game, arranged song, sum, WAV; source song removed before summing.
        return maxOf(frames*28, frames*16 + song*8) + 1024*1024
    }

    fun targets(plan: MontagePlan): List<BeatSync.Target> {
        val lookup = plan.candidates.associateBy { it.id }
        val points = mutableListOf<BeatSync.Target>()
        var cursor = 0L
        for (span in plan.spans) {
            if (cursor > 0) points += BeatSync.Target(cursor,false)
            for (id in span.eventIds) {
                val event = lookup.getValue(id)
                require(span.start <= event.protectStartTick &&
                    minOf(plan.sourceEnd,event.protectEndExclusiveTick) <= span.endExclusive)
                points += BeatSync.Target(cursor+event.firstChangedTick-span.start,true)
            }
            cursor += span.endExclusive-span.start
        }
        return points
    }

    fun render(context: Context, doc: ProjectDocument, output: File, check: () -> Unit): File {
        val plan = requireNotNull(doc.montagePlan)
        EditNet.verifyTimeline(doc,plan)
        val video = doc.assets.single { it.id == plan.assetId }
        val song = doc.assets.singleOrNull { it.id == doc.autoConfig.musicAssetId }
        val dir = requireNotNull(output.parentFile)
        require(dir.usableSpace > workspace(doc)+64L*1024*1024) { "Free more space for stereo mixing." }
        val game = File.createTempFile("game-", ".f32", dir)
        val temps = mutableListOf(game)
        fun temp() = File.createTempFile("song-", ".f32", dir).also { temps.add(it) }
        val frames = StreamingPcm.framesFor(doc.totalDurationUs).toInt()
        var lastCheck = 0L
        fun guard() {
            check()
            val now = System.nanoTime()
            if (now-lastCheck > 500_000_000L) {
                require(dir.usableSpace > 64L*1024*1024) { "Low storage while mixing." }
                lastCheck = now
            }
        }
        try {
            val points = targets(plan)
            val byId = plan.candidates.associateBy { it.id }
            val blocked = mutableSetOf<Long>()
            for ((i,span) in plan.spans.withIndex()) {
                val clip = doc.videoClips[i]
                for (id in span.eventIds) {
                    val e = byId.getValue(id)
                    if (e.protectStartTick - span.start < 300000) blocked.add(clip.timelineStartUs*6)
                    if (span.endExclusive - e.protectEndExclusiveTick < 300000) blocked.add(clip.timelineEndUs*6)
                }
            }
            val safeCuts = points.filter { it.candidate || it.tick !in blocked }
            if (video.hasAudio) StreamingPcm.raw(game,doc.totalDurationUs,::guard) { bus ->
                for (clip in doc.videoClips) {
                    guard()
                    val audio = AudioClip(assetId = video.id,label = video.displayName,
                        timelineStartUs = clip.timelineStartUs, sourceStartUs = clip.sourceStartUs,
                        sourceEndUs = clip.sourceEndUs,volume = 1f)
                    VyomynMultiTrackAudioMixer.decode(context,video,audio,bus,::guard)
                }
            }
            val arranged = song?.let {
                val raw = temp()
                val music = temp()
                StreamingPcm.raw(raw,it.durationUs,::guard) { bus ->
                    val clip = doc.audioClips.single().copy(sourceEndUs = it.durationUs, volume = 1f)
                    VyomynMultiTrackAudioMixer.decode(context,it,clip,bus,::guard)
                }
                StereoBus(raw,StreamingPcm.framesFor(it.durationUs).toInt()).use { source ->
                    val warp = GhostMix.arrange(source,frames,points,::guard)
                    Wsola().write(source,music,frames,warp,::guard)
                }
                raw.delete()
                music
            }
            StreamingPcm.render(output,doc.totalDurationUs,::guard) { bus ->
                (if (video.hasAudio) StereoBus(game,frames) else null).use { gameplay ->
                    arranged?.let { StereoBus(it,frames) }.use { music ->
                        GhostMix.render(gameplay,music,frames,safeCuts,::guard,bus::append)
                    }
                }
            }
            return output
        } finally {
            temps.forEach { it.delete() }
        }
    }
}
