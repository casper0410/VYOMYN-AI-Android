package com.vyomyn.ai.media.audio

import android.content.Context
import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.beat.*
import com.vyomyn.ai.ghost.edit.EditNet
import com.vyomyn.ai.ghost.edit.MontagePlan
import java.io.File
import java.security.MessageDigest
import com.vyomyn.ai.ghost.sniper.SniperMotion
import com.vyomyn.ai.ghost.sniper.SniperRequest
import com.vyomyn.ai.ghost.sniper.SniperSync
import com.vyomyn.ai.ghost.sniper.SniperSyncPlan
import com.vyomyn.ai.ghost.creative.*
import com.vyomyn.ai.media.effects.GhostEffect

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object MontageAudio {
    private const val maxDurationUs = BeatSync.MAX_SECONDS * 1_000_000L
    fun active(doc: ProjectDocument) = doc.hasPinnedMontage &&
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

    private fun decodeSong(context: Context, doc: ProjectDocument, song: MediaAssetRef,
                           raw: File, check: () -> Unit) {
        StreamingPcm.raw(raw, song.durationUs, check) { bus ->
            val clip = doc.audioClips.single().copy(sourceEndUs = song.durationUs, volume = 1f)
            VyomynMultiTrackAudioMixer.decode(context, song, clip, bus, check)
        }
    }

    private fun pcmHash(raw: File, check: () -> Unit): String {
        val sha = MessageDigest.getInstance("SHA-256")
        raw.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                check()
                val size = input.read(buffer)
                if (size < 0) break
                sha.update(buffer, 0, size)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    data class SniperRhythm(val plan: SniperSyncPlan, val musicPeaks: List<Small0Peak>?)

    /** Called while MontageService holds the heavy-media lock. Same BeatSync and decoder
     * as preview/export, with a pinned original target clock and bounded scratch storage. */
    fun prepareSniper(context: Context, doc: ProjectDocument, pts: LongArray,
                      request: SniperRequest, check: () -> Unit): SniperRhythm {
        val base = requireNotNull(doc.montagePlan)
        EditNet.verifyTimeline(doc, base)
        SniperSync.validateRequest(base, pts, request)
        val song = doc.assets.singleOrNull { it.id == doc.autoConfig.musicAssetId && it.kind == MediaAssetKind.AUDIO }
            ?: error("Select music before planning sniper synchronization.")
        val cache = context.cacheDir
        require(song.durationUs in 100_000L..maxDurationUs && doc.totalDurationUs in 1L..maxDurationUs) {
            "Sniper beat planning supports up to twelve minutes."
        }
        val reserve = 64L * 1024 * 1024
        require(cache.usableSpace > workspace(doc) + reserve) { "Free more space for sniper beat planning." }
        val raw = File.createTempFile("sniper-song-", ".f32", cache)
        var lastCheck = 0L
        fun guard() {
            check()
            val now = System.nanoTime()
            if (now - lastCheck > 500_000_000L) {
                require(cache.usableSpace > reserve) { "Low storage while planning sniper synchronization." }
                lastCheck = now
            }
        }
        try {
            decodeSong(context, doc, song, raw, ::guard)
            val hash = pcmHash(raw, ::guard)
            var cues = emptyList<BeatSync.Cue>()
            var peaks: List<Small0Peak>? = null
            StereoBus(raw, StreamingPcm.framesFor(song.durationUs).toInt()).use { bus ->
                peaks = Small0Music.analyze(context, bus, hash, ::guard)
                val frames = StreamingPcm.framesFor(doc.totalDurationUs).toInt()
                var original = emptyList<BeatSync.Cue>()
                val warp = GhostMix.arrange(bus, frames, SniperSync.targets(base, request.impacts, includeProxies = false),
                    ::guard, peaks, sourceRhythm = { original = it },
                    preciseOnsets = request.impacts.any { it.acousticTick != null })
                if (original.isNotEmpty()) {
                    val wsola = Wsola()
                    cues = wsola.mapCues(bus, frames, wsola.offsets(bus, frames, warp, ::guard), original, ::guard)
                }
            }
            return SniperRhythm(SniperSync.compile(base, pts, request, song.id, hash, cues, ::guard), peaks)
        } finally {
            raw.delete()
        }
    }

    /** Analyze the existing music clock before the director runs; no video decoding. */
    fun creativeCandidates(context: Context, doc: ProjectDocument, check: () -> Unit): Direction.Plan {
        val plan = requireNotNull(doc.montagePlan)
        val song = doc.assets.singleOrNull { it.id == doc.autoConfig.musicAssetId }
            ?: return Direction.plan(doc, allSafeJoins = true)
        if (song.durationUs !in 100_000L..maxDurationUs || doc.totalDurationUs !in 1L..maxDurationUs ||
            context.cacheDir.usableSpace <= workspace(doc) + 64L*1024*1024) return Direction.plan(doc, allSafeJoins = true)
        val raw = File.createTempFile("gemma-song-", ".f32", context.cacheDir)
        try {
            decodeSong(context, doc, song, raw, check)
            var cues = emptyList<BeatSync.Cue>()
            StereoBus(raw, StreamingPcm.framesFor(song.durationUs).toInt()).use { bus ->
                val pins = context.getSharedPreferences("ghost_creative_v1", Context.MODE_PRIVATE)
                val legacyKey = "${doc.id}/${plan.revision}/${plan.evidenceSha256}/${song.id}"
                val sniper = doc.sniperSync
                val peaks = if (sniper != null) doc.sniperMusicPeaks
                    else if (Small0Music.enabled && !pins.contains(legacyKey))
                    Small0Music.analyze(context, bus, pcmHash(raw, check), check) else null
                val verified = doc.sniperVisualImpacts
                val baseline = if (sniper == null) plan else plan.copy(spans = sniper.originalSpans)
                val targets = if (sniper != null || verified.any { it.acousticTick != null })
                    SniperSync.targets(baseline, sniper?.impacts ?: verified, includeProxies = sniper?.version == 1)
                    else targets(baseline)
                val frames = StreamingPcm.framesFor(doc.totalDurationUs).toInt()
                var original = emptyList<BeatSync.Cue>()
                val warp = GhostMix.arrange(bus, frames, targets, check, peaks,
                    sourceRhythm = { original = it }, preciseOnsets = verified.any { it.acousticTick != null }) { cues = it }
                if (sniper?.version == 2) {
                    val wsola = Wsola()
                    cues = wsola.mapCues(bus, frames, wsola.offsets(bus, frames, warp, check), original, check)
                    SniperSync.verifyCues(baseline, sniper, cues)
                }
            }
            return Direction.plan(doc, cues, allSafeJoins = true)
        } finally { raw.delete() }
    }

    fun render(
        context: Context, doc: ProjectDocument, output: File,
        effect: (androidx.media3.common.Effect) -> Unit,
        progress: (String, Float?) -> Unit = { _, _ -> },
        check: () -> Unit
    ): File {
        val plan = requireNotNull(doc.montagePlan)
        EditNet.verifyTimeline(doc,plan)
        val video = doc.assets.single { it.id == plan.assetId }
        val song = doc.assets.singleOrNull { it.id == doc.autoConfig.musicAssetId }
        val pins = context.getSharedPreferences("ghost_creative_v1", Context.MODE_PRIVATE)
        val legacyKey = "${doc.id}/${plan.revision}/${plan.evidenceSha256}/${song?.id}"
        val experimentalNormal = song != null && doc.sniperSync == null && Small0Music.enabled && !pins.contains(legacyKey)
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
            val sniper = doc.sniperSync
            val verified = sniper?.takeIf { it.version == 2 }?.impacts ?: doc.sniperVisualImpacts
            val newImpacts = verified.filter { it.acousticTick != null }
            val points = if (sniper?.version == 2 || newImpacts.isNotEmpty())
                SniperSync.targets(plan, verified, includeProxies = false)
                else targets(plan)
            val musicTargets = if (sniper == null) points else {
                require(song?.id == sniper.musicAssetId) { "Sniper soundtrack changed." }
                val baseline = plan.copy(spans = sniper.originalSpans)
                require(SniperSync.apply(baseline, null, sniper) == plan) { "Sniper timeline changed." }
                SniperSync.targets(baseline, sniper.impacts, includeProxies = sniper.version == 1)
            }
            var beats = emptyList<BeatSync.Cue>()
            val joins = Direction.plan(doc).joins.associateBy { it.us }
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
                bus.equalPower = true
                for ((index, clip) in doc.videoClips.withIndex()) {
                    guard()
                    progress("Reading gameplay audio · clip ${index + 1} of ${doc.videoClips.size}",
                        index.toFloat() / doc.videoClips.size)
                    val l = if (clip.timelineStartUs in joins) Direction.HALF else 0L
                    val r = if (clip.timelineEndUs in joins) Direction.HALF else 0L
                    val audio = AudioClip(assetId = video.id,label = video.displayName,
                        timelineStartUs = clip.timelineStartUs-l, sourceStartUs = clip.sourceStartUs-l,
                        sourceEndUs = clip.sourceEndUs+r,volume = 1f,fadeInUs = l*2,fadeOutUs = r*2)
                    VyomynMultiTrackAudioMixer.decode(context,video,audio,bus,::guard)
                }
            }
            val arranged = song?.let {
                val raw = temp()
                val music = temp()
                progress("Reading music", null)
                decodeSong(context, doc, it, raw, ::guard)
                if (sniper != null) require(pcmHash(raw, ::guard) == sniper.pcmSha256) { "Sniper soundtrack changed." }
                progress("Analyzing rhythm and arranging music", null)
                StereoBus(raw,StreamingPcm.framesFor(it.durationUs).toInt()).use { source ->
                    val peaks = if (sniper != null) doc.sniperMusicPeaks else if (experimentalNormal)
                        Small0Music.analyze(context, source, pcmHash(raw, ::guard), ::guard) else null
                    var original = emptyList<BeatSync.Cue>()
                    val warp = GhostMix.arrange(source, frames, musicTargets, ::guard, peaks,
                        sourceRhythm = { original = it }, preciseOnsets = newImpacts.isNotEmpty()) { cues -> beats = cues }
                    val wsola = Wsola()
                    val offsets = wsola.offsets(source, frames, warp, ::guard)
                    if (sniper?.version == 2) {
                        beats = wsola.mapCues(source, frames, offsets, original, ::guard)
                        SniperSync.verifyCues(plan.copy(spans = sniper.originalSpans), sniper, beats)
                    }
                    wsola.writeScheduled(source,music,frames,offsets,::guard)
                }
                raw.delete()
                music
            }
            val creative = Direction.plan(doc,beats)
            if (creative.bakesVisuals()) progress("Preparing visual transitions", null)
            val visuals = if (creative.bakesVisuals())
                CreativeFrames.prepare(context,doc,creative,::guard) else null
            if (visuals != null) effect(GhostEffect(visuals))
            val ramps = SniperMotion.ramps(doc).values.toList()
            val sourceFrame: ((Int) -> Double)? = if (ramps.isEmpty()) null else { i ->
                val t = i * (1_000_000.0 / StreamingPcm.RATE)
                val index = ramps.binarySearchBy(t.toLong()) { it.outputStartUs }.let { if (it < 0) -it - 2 else it }
                val source = ramps.getOrNull(index)?.sourceTime(t) ?: t
                if (source == t) i.toDouble() else source * (StreamingPcm.RATE / 1_000_000.0)
            }
            StreamingPcm.render(output,doc.totalDurationUs,::guard) { bus ->
                (if (video.hasAudio) StereoBus(game,frames,sourceFrame) else null).use { gameplay ->
                    arranged?.let { StereoBus(it,frames) }.use { music ->
                        progress("Balancing stereo audio", null)
                        var written = 0
                        GhostMix.render(gameplay, music, frames, safeCuts, ::guard, { left, right ->
                            bus.append(left, right)
                            written++
                            if (written % StreamingPcm.RATE == 0 || written == frames) {
                                progress("Writing stereo mix", written.toFloat() / frames)
                            }
                        }, joins.keys)
                    }
                }
            }
            // Fail closed on a different mix or creative decision for the same revision.
            progress("Verifying stereo mix", null)
            val sha = java.security.MessageDigest.getInstance("SHA-256")
            val visualRevision = doc.sniperVisualImpacts.isNotEmpty()
            val visualFingerprint = if (visualRevision) creative.copy(beats = emptyList()).toString().removeSuffix(", beats=[])") + ")"
                else "Plan(joins=${creative.joins}, accents=${creative.accents})"
            sha.update(visualFingerprint.toByteArray())
            if (visualRevision) sha.update(ramps.toString().toByteArray())
            if (sniper != null) sha.update(sniper.toString().toByteArray())
            doc.sniperMusicPeaks?.let { sha.update(it.toString().toByteArray()) }
            sha.update(visuals?.sides.toString().toByteArray())
            output.inputStream().use { input ->
                val bytes = ByteArray(65536)
                while (true) {
                    guard()
                    val size = input.read(bytes)
                    if (size < 0) break
                    sha.update(bytes,0,size)
                }
            }
            val fingerprint = sha.digest().joinToString("") { "%02x".format(it) }
            val key = legacyKey + when {
                doc.gemmaCreativePlan != null -> "/gemma-visual-v1"
                newImpacts.isNotEmpty() -> "/sniper-acoustic-v2"
                visualRevision -> "/sniper-visual-v1"
                sniper != null -> "/sniper-v1"
                experimentalNormal -> "/small0-v1"
                else -> ""
            }
            val prior = pins.getString(key,null)
            require(prior == null || prior == fingerprint) { "GHOST mix or timeline changed. Check the original media." }
            if (prior == null) require(pins.edit().putString(key,fingerprint).commit())
            return output
        } finally {
            temps.forEach { it.delete() }
        }
    }
}
