package com.vyomyn.ai.ghost

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.AtomicFile
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.core.performance.ThermalTier
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.*
import com.vyomyn.ai.ghost.edit.ReplayCreativeSampler
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream

internal fun replayAnalyzer(context: Context, storage: ProjectStorageManager, policy: ResourcePolicyManager): ReplayAnalyzer =
    AndroidReplayAnalyzer(context.applicationContext, storage, policy)

private class AndroidReplayAnalyzer(
    val context: Context, val storage: ProjectStorageManager, val policy: ResourcePolicyManager
) : ReplayAnalyzer {
    override val calibration = AdaptiveReplayCalibration(context, policy)
    private val busy = Mutex()
    private val json = Json { encodeDefaults = true }

    private fun hash(asset: MediaAssetRef, checkpoint: () -> Unit): String {
        val stream = asset.managedCopyPath?.let { File(it).inputStream() }
            ?: context.contentResolver.openInputStream(Uri.parse(asset.uriString))
        val sha = MessageDigest.getInstance("SHA-256")
        checkNotNull(stream).use {
            val chunk = ByteArray(256 * 1024)
            while (true) {
                checkpoint()
                val count = it.read(chunk)
                if (count < 0) break
                sha.update(chunk, 0, count)
            }
        }
        return sha.digest().hex()
    }

    override suspend fun analyze(
        projectId: String, asset: MediaAssetRef, singlePlayerImmersive: Boolean, adaptive: Boolean,
        progress: (String, Float) -> Unit
    ): ReplayEvidence = analyzeReplay(projectId, asset, singlePlayerImmersive, null, adaptive, progress)

    override suspend fun analyzeCalibrated(
        projectId: String, asset: MediaAssetRef, profile: ReplayHudProfile, adaptive: Boolean,
        progress: (String, Float) -> Unit
    ): ReplayEvidence = analyzeReplay(projectId, asset, true, profile.counter.counterField(), adaptive, progress, profile.povRegion, profile.povTimeUs)

    private suspend fun analyzeReplay(
        projectId: String, asset: MediaAssetRef, singlePlayerImmersive: Boolean, counter: HudRegion?,
        adaptive: Boolean, progress: (String, Float) -> Unit,
        povRegion: HudRegion? = null, povTimeUs: Long? = null
    ): ReplayEvidence = withContext(Dispatchers.IO) {
        require(singlePlayerImmersive && asset.kind == MediaAssetKind.VIDEO && !asset.isMissing)
        require(asset.managedCopyPath != null || Uri.parse(asset.uriString).scheme == "content")
        require(projectId.matches(Regex("[A-Za-z0-9_-]+")))
        val lease = UUID.randomUUID().toString()
        check(busy.tryLock()) { "Analysis is already active" }
        try {
            storage.acquireProjectLease(projectId, lease)
            check(storage.hasEnoughStorage(8L * 1024 * 1024)) { "Insufficient storage for analysis" }
            val start = SystemClock.elapsedRealtime()
            val job = coroutineContext
            fun checkpoint() {
                job.ensureActive()
                check(!policy.policy.value.shouldInterruptHeavyBackgroundWork) { "Analysis stopped for critical heat" }
            }
            checkpoint()
            progress("Checking recording", Float.NaN)
            val source = hash(asset, ::checkpoint)
            val decoder = ReplayDecoder(context, asset, ::checkpoint, counter)
            require((povRegion == null) == (povTimeUs == null))
            if (povRegion != null) decoder.lockPov(povRegion, requireNotNull(povTimeUs))
            val result = CounterNet(context.assets).use { model ->
                scan(decoder, model, source, adaptive, povRegion != null, counter != null && adaptive, start, progress)
            }
            progress("Verifying source", Float.NaN)
            check(hash(asset, ::checkpoint) == source) { "Recording changed during analysis" }
            checkpoint()
            val final = result.copy(
                counterRegion = counter, povRegion = povRegion, povTimeUs = povTimeUs,
                diagnostics = result.diagnostics.copy(elapsedMs = SystemClock.elapsedRealtime() - start)
            )
            progress("Saving evidence", Float.NaN)
            writeEvidence(projectId, final, ::checkpoint)
            final
        } finally {
            try { storage.releaseProjectLease(projectId, lease) } finally { busy.unlock() }
        }
    }

    private fun scan(
        decoder: ReplayDecoder, model: CounterNet, source: String, adaptive: Boolean, povLocked: Boolean,
        qualifyTransitions: Boolean, start: Long,
        progress: (String, Float) -> Unit
    ): ReplayEvidence {
        val sampler = BaselineSampler()
        val pixels = CounterPixels()
        val times = ArrayList<Long>()
        val rows = mutableListOf<CounterObservation>()
        var inferenceNs = 0L
        var calls = 0
        fun observe(frame: Int, us: Long, sample: ReplayDecoder.Sample, window: Int?): CounterObservation {
            val rgb = sample.rgb
            val ratio = pixels.ratio(rgb)
            val hit = if (sample.owned != false && ratio > HUD_THRESHOLD) {
                val begin = System.nanoTime()
                val pair = model.infer(rgb)
                inferenceNs += System.nanoTime() - begin
                calls++
                pair.takeIf { !qualifyTransitions || model.hasReliableRead(it.second) }
            } else null
            return CounterObservation(frame, us, ticks(us), ratio, hit?.first, hit?.second, window = window, povOwned = sample.owned)
        }
        val baselineStart = SystemClock.elapsedRealtime()
        val ownedRanges = if (povLocked) mutableListOf<PovRange>() else null
        var ownedStart: Long? = null
        val recordOwnership = ownedRanges?.let { ranges ->
            { us: Long, owned: Boolean ->
                val from = ownedStart
                if (owned && from == null) ownedStart = ticks(us)
                if (!owned && from != null) {
                    ranges += PovRange(from, ticks(us))
                    ownedStart = null
                }
            }
        }
        val creative = mutableListOf<CreativeSample>()
        val creativeSampler = ReplayCreativeSampler()
        val capture: ((Long, ByteArray) -> Unit)? = if (qualifyTransitions) { us, rgb ->
            creative.add(creativeSampler.sample(ticks(us), rgb))
        } else null
        decoder.decodeOwned(onOwnership = recordOwnership, onCreative = capture) { us, read ->
            val index = times.size
            times += us
            if (index % 60 == 0) {
                val snapshot = policy.policy.value
                if (snapshot.thermalTier.severityRank >= ThermalTier.SEVERE.severityRank) SystemClock.sleep(40)
                progress("Scanning", us.toFloat() / decoder.durationUs)
            }
            if (sampler.due(ticks(us))) {
                val sample = read()
                if (qualifyTransitions || sample.owned != null || sampler.fresh(sample.rgb)) rows += observe(index, us, sample, null)
            }
        }
        ownedStart?.let { checkNotNull(ownedRanges).add(PovRange(it, ticks(decoder.durationUs))) }
        val pts = times.toLongArray()
        val timeline = CounterTimeline(source, pts, decoder.durationUs, ownedRanges)
        val baseline = correct(rows, ownedRanges)
        val candidates = timeline.baseline(baseline)
        val windows = windows(baseline, ticks(decoder.durationUs), qualifyTransitions)
        val dense = mutableListOf<CounterObservation>()
        val adaptiveStart = SystemClock.elapsedRealtime()
        if (adaptive) windows.forEachIndexed { index, window ->
            progress("Reviewing window ${index + 1} of ${windows.size}", index.toFloat() / windows.size)
            decoder.decodeOwned(window.start / 6, window.endInclusive / 6) { us, read ->
                if (ticks(us) >= window.start) {
                    val frame = pts.binarySearch(us)
                    check(frame >= 0) { "Dense frame absent from baseline clock" }
                    val sample = read()
                    check(ownedRanges == null || sample.owned == (ownedRanges.ownedAt(ticks(us)) != null)) {
                        "Player POV differs between decoder passes"
                    }
                    dense += observe(frame, us, sample, index + 1)
                }
            }
        }
        val (events, issues) = if (adaptive) timeline.recover(candidates, windows, dense, qualifyTransitions)
            else candidates to emptyList()
        val end = SystemClock.elapsedRealtime()
        return ReplayEvidence(
            source, CounterNet.SHA, decoder.crop.rotation, decoder.durationUs, pts, baseline, windows,
            adaptive, dense, events.mapIndexed { index, event ->
                event.copy(id = "$source:${index + 1}")
            }, issues, ReplayDiagnostics(
                decoder.name, decoder.hardware, "BT.601 limited SDR", sampler.duplicates, calls,
                inferenceNs / 1_000_000, adaptiveStart - baselineStart, end - adaptiveStart, end - start
            ), ownedPovRanges = ownedRanges, qualificationVersion = if (qualifyTransitions) 1 else 0,
            creativeSamples = creative
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun writeEvidence(project: String, result: ReplayEvidence, checkpoint: () -> Unit) {
        check(storage.hasEnoughStorage(8L * 1024 * 1024)) { "Insufficient storage for evidence" }
        val mode = if (result.adaptiveEnabled) "adaptive" else "baseline"
        val file = AtomicFile(File(storage.projectDir(project), "ghost-$mode-${result.sourceSha256}.json"))
        val output = file.startWrite()
        try {
            val buffered = output.buffered()
            json.encodeToStream(result, buffered)
            buffered.flush()
            checkpoint()
            file.finishWrite(output)
        } catch (failure: Throwable) {
            file.failWrite(output)
            throw failure
        }
    }
}

// Rebuild registry membership from observations before allowing any timeline conversion.
internal fun verifyReplay(scan: ReplayEvidence) {
    require(scan.modelSha256 == CounterNet.SHA && scan.adaptiveEnabled)
    require((scan.povRegion == null) == (scan.povTimeUs == null))
    require((scan.povRegion == null) == (scan.ownedPovRanges == null)) {
        "Reanalyze the locked recording for complete player POV coverage."
    }
    scan.ownedPovRanges?.let { ranges ->
        val frameTicks = LongArray(scan.framePtsUs.size) { ticks(scan.framePtsUs[it]) }
        var lastEnd = -1L
        for (range in ranges) {
            require(range.start > lastEnd && range.endExclusive > range.start &&
                frameTicks.binarySearch(range.start) >= 0 &&
                (range.endExclusive == ticks(scan.durationUs) || frameTicks.binarySearch(range.endExclusive) >= 0))
            lastEnd = range.endExclusive
        }
    }
    for (rows in listOf(scan.baseline, scan.dense)) {
        var previous = -1
        for (r in rows) {
            require(r.frame > previous && scan.framePtsUs[r.frame] == r.ptsUs && ticks(r.ptsUs) == r.tick)
            require((r.povOwned == null) == (scan.povRegion == null))
            require(r.povOwned != false || (r.raw == null && r.corrected == null))
            require(scan.ownedPovRanges == null || r.povOwned == (scan.ownedPovRanges.ownedAt(r.tick) != null))
            previous = r.frame
        }
    }
    require(correct(scan.baseline.map { it.copy(corrected = it.raw) }, scan.ownedPovRanges) == scan.baseline)
    require(scan.qualificationVersion in 0..1)
    var priorCreative = -750_000L
    require(scan.creativeSamples.size <= scan.durationUs / 125_000L + 1)
    for (sample in scan.creativeSamples) {
        require(sample.tick % 6 == 0L && sample.tick - priorCreative >= 750_000L &&
            scan.framePtsUs.binarySearch(sample.tick / 6) >= 0)
        require(scan.ownedPovRanges == null || scan.ownedPovRanges.ownedAt(sample.tick) != null)
        require(listOf(sample.movement, sample.dark, sample.mid, sample.light, sample.saturation).all { it in 0f..1f } &&
            sample.dark <= sample.mid && sample.mid <= sample.light &&
            sample.redBlueCast in -.18f.. .18f && sample.greenCast in -.18f.. .18f)
        priorCreative = sample.tick
    }
    val qualifyTransitions = scan.qualificationVersion == 1
    require(windows(scan.baseline, ticks(scan.durationUs), qualifyTransitions) == scan.windows)
    val timeline = CounterTimeline(scan.sourceSha256, scan.framePtsUs, scan.durationUs, scan.ownedPovRanges)
    val (events, issues) = timeline.recover(timeline.baseline(scan.baseline), scan.windows, scan.dense, qualifyTransitions)
    require(issues == scan.issues && events.mapIndexed { i, event ->
        event.copy(id = "${scan.sourceSha256}:${i + 1}")
    } == scan.candidates) { "Evidence registry does not match the scanner observations." }
}
