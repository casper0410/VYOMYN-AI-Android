package com.vyomyn.ai.feature.diagnostics

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.media3.common.Player
import com.vyomyn.ai.BuildConfig
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.*
import com.vyomyn.ai.ghost.beat.BeatSync
import com.vyomyn.ai.ghost.creative.Direction
import com.vyomyn.ai.ghost.creative.GemmaDirector
import com.vyomyn.ai.ghost.edit.ScanReview
import com.vyomyn.ai.ghost.edit.ScanReviewDecision
import com.vyomyn.ai.ghost.sniper.SniperMotion
import com.vyomyn.ai.media.audio.MontageAudio
import com.vyomyn.ai.media.export.ExportBackendOutcome
import com.vyomyn.ai.media.export.ExportCancellationToken
import com.vyomyn.ai.media.export.ExportCancelReason
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class BenchEvent(val after: Int, val ptsUs: Long)
internal data class BenchMatch(val matched: Int, val falsePositives: Int, val missed: Int)
internal fun matchBenchEvents(expected: List<BenchEvent>, actual: List<BenchEvent>, toleranceUs: Long): BenchMatch {
    require(toleranceUs in 0L..2_000_000L)
    // For the same counter value, chronological matching maximizes matches within a fixed tolerance.
    var matched = 0
    for (value in (expected.map { it.after } + actual.map { it.after }).toSet()) {
        val e = expected.filter { it.after == value }.map { it.ptsUs }.sorted()
        val a = actual.filter { it.after == value }.map { it.ptsUs }.sorted()
        var i = 0
        var j = 0
        while (i < e.size && j < a.size) {
            val delta = a[j] - e[i]
            when {
                delta < -toleranceUs -> j++
                delta > toleranceUs -> i++
                else -> { matched++; i++; j++ }
            }
        }
    }
    return BenchMatch(matched, actual.size - matched, expected.size - matched)
}

internal data class BenchInputs(val hp: Uri?, val snd: Uri?, val music: Uri?, val truth: Uri?, val gemma: Uri?,
                                val targeted: Boolean = false)
internal data class BenchRow(val name: String, val status: String, val detail: String)
internal data class BenchUi(val running: Boolean = false, val stage: String = "", val progress: Float? = null,
    val rows: List<BenchRow> = emptyList(), val folder: File? = null)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class DeviceBenchmarkRunner(private val context: Context, private val container: AppContainer) {
    private val base = File(context.filesDir, "device-benchmarks").apply { mkdirs() }
    private val previous = base.listFiles()?.filter { it.isDirectory && File(it, "report.json").isFile }
        ?.maxByOrNull { File(it, "report.json").lastModified() }
    private val _ui = MutableStateFlow(BenchUi(folder = previous))
    val ui = _ui.asStateFlow()
    private val _player = MutableStateFlow<Player?>(null)
    val player = _player.asStateFlow()
    @Volatile private var exportToken: ExportCancellationToken? = null
    private val records = JSONArray()
    private val observations = JSONArray()
    private var folder: File? = null
    private var runStarted = 0L
    private var cpuStarted = 0L
    private var peakPssKb = 0
    private var peakJavaBytes = 0L
    private var stagePssKb = 0
    private var stageJavaBytes = 0L
    private var minBattery = 100
    private var thermal = mutableSetOf<String>()
    private var phase = "idle"
    private var truth: JSONArray? = null
    private var cancelled = false

    fun cancel() { exportToken?.cancel() }
    @Synchronized private fun sample() {
        val p = container.resourcePolicyManager.policy.value
        val pss = Debug.getPss().toInt()
        peakPssKb = maxOf(peakPssKb, pss)
        stagePssKb = maxOf(stagePssKb, pss)
        val runtime = Runtime.getRuntime()
        val javaBytes = runtime.totalMemory() - runtime.freeMemory()
        peakJavaBytes = maxOf(peakJavaBytes, javaBytes)
        stageJavaBytes = maxOf(stageJavaBytes, javaBytes)
        minBattery = minOf(minBattery, p.batteryLevelPercent)
        thermal.add(p.thermalTier.toString())
    }
    private fun updateStage(name: String, progress: Float? = null) {
        _ui.value = _ui.value.copy(stage = name, progress = progress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f))
    }
    private fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
        pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
    }
    @Synchronized private fun persist() {
        val dir = folder ?: return
        val report = json("schema" to "vyomyn.device-benchmark/1", "device" to (Build.MANUFACTURER + " " + Build.MODEL),
            "sdk" to Build.VERSION.SDK_INT, "applicationId" to BuildConfig.APPLICATION_ID,
            "version" to BuildConfig.VERSION_NAME, "buildSha" to BuildConfig.DIAGNOSTIC_BUILD_SHA, "phase" to phase, "cancelled" to cancelled,
            "elapsedMs" to (SystemClock.elapsedRealtime() - runStarted), "processCpuMs" to (android.os.Process.getElapsedCpuTime() - cpuStarted),
            "peakSampledPssKb" to peakPssKb, "peakSampledJavaBytes" to peakJavaBytes, "minimumBatteryPercent" to minBattery,
            "thermalTiersObserved" to JSONArray(thermal.toList()), "results" to records, "observations" to observations,
            "limitations" to JSONArray(listOf("Runtime counters prove calls and outputs, not artistic quality or exact synchronization.", "PSS and Java heap are sampled process metrics, not GPU memory.",
                "Preview requires a real rendered first-frame callback and advancing playback.",
                "A validated MP4 does not establish visual quality, exact AAC beat alignment or every Pro UI operation.",
                "Only independently labelled source events can establish detection precision and recall.")))
        val out = android.util.AtomicFile(File(dir, "report.json"))
        val stream = out.startWrite()
        try { stream.write(report.toString(2).toByteArray(Charsets.UTF_8)); out.finishWrite(stream) }
        catch (e: Exception) { out.failWrite(stream); throw e }
    }
    private fun record(name: String, status: String, detail: String, elapsedMs: Long = 0L, metrics: JSONObject? = null) {
        records.put(json("test" to name, "status" to status, "detail" to detail, "elapsedMs" to elapsedMs, "metrics" to metrics))
        _ui.value = _ui.value.copy(rows = _ui.value.rows + BenchRow(name, status, detail))
        persist()
    }
    private suspend fun <T : Any> stage(name: String, block: suspend () -> Pair<T, JSONObject>): T? {
        currentCoroutineContext().ensureActive()
        updateStage(name)
        val start = SystemClock.elapsedRealtime()
        BenchmarkTrace.drain()
        synchronized(this) { stagePssKb = 0; stageJavaBytes = 0L }
        sample()
        return try {
            val (value, metrics) = block()
            sample()
            synchronized(this) {
                metrics.put("peakSampledPssKb", stagePssKb).put("peakSampledJavaBytes", stageJavaBytes)
            }
            record(name, "EXECUTED", "See measured evidence.", SystemClock.elapsedRealtime() - start, metrics.put("runtimeTrace", BenchmarkTrace.drain()))
            value
        } catch (e: CancellationException) {
            record(name, "CANCELLED", "Cancelled", SystemClock.elapsedRealtime() - start)
            throw e
        } catch (e: Exception) {
            record(name, "FAIL", (e.message ?: e.javaClass.simpleName), SystemClock.elapsedRealtime() - start,
                json("exception" to e.stackTraceToString(), "runtimeTrace" to BenchmarkTrace.drain()))
            null
        } catch (e: LinkageError) {
            record(name, "FAIL", e.javaClass.simpleName, SystemClock.elapsedRealtime() - start,
                json("exception" to e.stackTraceToString(), "runtimeTrace" to BenchmarkTrace.drain()))
            null
        }
    }

    private fun accuracy(label: String, scan: ReplayEvidence, ready: List<CounterChange>) {
        val fixtures = truth
        val matching = (0 until (fixtures?.length() ?: 0)).map { fixtures!!.getJSONObject(it) }
            .singleOrNull { it.optString("sourceSha256") == scan.sourceSha256 }
        if (matching == null) {
            record(label + " accuracy", "NOT_TESTED", "No independent event labels matching this source SHA-256.")
            return
        }
        try {
            val rows = matching.getJSONArray("events")
            val expected = (0 until rows.length()).map { index ->
                val e = rows.getJSONObject(index)
                BenchEvent(e.getInt("after"), e.getLong("ptsUs"))
            }
            require(expected.all { it.ptsUs in 0 until scan.durationUs && it.after >= 0 })
            val actual = ready.map { BenchEvent(it.after, it.firstChangedTick / 6L) }
            val tolerance = matching.optLong("toleranceUs", 150_000L)
            val m = matchBenchEvents(expected, actual, tolerance)
            val precision = if (actual.isEmpty()) null else m.matched.toDouble() / actual.size
            val recall = if (expected.isEmpty()) null else m.matched.toDouble() / expected.size
            record(label + " accuracy", if (m.falsePositives == 0 && m.missed == 0) "PASS" else "FAIL",
                "Independent labelled event comparison", metrics = json("matched" to m.matched, "falsePositives" to m.falsePositives,
                    "missed" to m.missed, "precision" to precision, "recall" to recall, "toleranceUs" to tolerance))
        } catch (e: Exception) {
            record(label + " accuracy", "NOT_TESTED", "Invalid truth fixture: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    private suspend fun testPreview(doc: ProjectDocument, mix: com.vyomyn.ai.ghost.edit.MontageService.Preview?): JSONObject =
        withContext(Dispatchers.Main.immediate) {
            val policy = container.resourcePolicyManager
            check(!policy.exportPending && policy.mediaStage.tryLock()) { "Media resources busy." }
            val controller = container.createPreviewController(montage = true)
            var player: Player? = null
            var firstFrame = false
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() { firstFrame = true }
            }
            try {
                controller.setMontageAudio(mix?.file, mix?.effect)
                controller.prepareForProject(doc)
                val activePlayer = checkNotNull(controller.player)
                player = activePlayer
                activePlayer.addListener(listener)
                _player.value = activePlayer
                val started = SystemClock.elapsedRealtime()
                controller.setPlaying(true)
                withTimeout(30_000L) {
                    while (!firstFrame || controller.currentTimelinePositionUs(doc) < minOf(300_000L, doc.totalDurationUs / 4)) {
                        controller.events.value.errorMessage?.let { error(it) }
                        activePlayer.playerError?.let { throw it }
                        delay(80)
                    }
                }
                val playbackMs = SystemClock.elapsedRealtime() - started
                controller.setPlaying(false)
                val target = doc.totalDurationUs / 2
                val seekStart = SystemClock.elapsedRealtime()
                controller.seekToTimelineUs(target, doc)
                withTimeout(20_000L) {
                    while (kotlin.math.abs(controller.currentTimelinePositionUs(doc) - target) > 150_000L ||
                        activePlayer.playbackState != Player.STATE_READY) {
                        controller.events.value.errorMessage?.let { error(it) }
                        activePlayer.playerError?.let { throw it }
                        delay(80)
                    }
                }
                json("firstFrameAndPlaybackMs" to playbackMs, "seekMs" to (SystemClock.elapsedRealtime() - seekStart),
                    "seekTargetUs" to target, "firstFrameRendered" to firstFrame)
            } catch (e: TimeoutCancellationException) {
                throw IllegalStateException("Preview did not render or seek within the diagnostic observation window.", e)
            } finally {
                player?.removeListener(listener)
                _player.value = null
                controller.release()
                policy.mediaStage.unlock()
            }
        }

    private suspend fun testExport(label: String, doc: ProjectDocument) {
        stage(label + " export") {
            val policy = container.resourcePolicyManager
            check(!policy.exportPending && policy.mediaStage.tryLock()) { "Media resources busy." }
            val token = ExportCancellationToken(UUID.randomUUID().toString())
            exportToken = token
            try {
                val output = File(checkNotNull(folder), label.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".mp4")
                val temp = File(output.parentFile, output.nameWithoutExtension + ".partial.mp4")
                val result = coroutineScope {
                    val guard = launch {
                        while (isActive) {
                            val p = policy.policy.value
                            if (p.shouldInterruptHeavyBackgroundWork) token.cancel(ExportCancelReason.THERMAL_CRITICAL)
                            if (p.lowMemoryPressure) token.cancel(ExportCancelReason.LOW_MEMORY)
                            delay(1000)
                        }
                    }
                    try {
                        container.exportBackend.exportProject(doc, temp, output, token) { progress, name ->
                            updateStage(label + ": " + name, progress)
                        }
                    } finally { guard.cancelAndJoin() }
                }
                when (result) {
                    is ExportBackendOutcome.Success -> {
                        val v = result.validation
                        val expected = doc.exportSettings.aspectRatio.resolveDimensions(doc.exportSettings.resolution.shortEdge)
                        check(v.isValid && v.width == expected.first && v.height == expected.second)
                        Unit to json("width" to v.width, "height" to v.height, "durationUs" to v.durationUs,
                            "bytes" to v.fileSizeBytes, "decodedFramesChecked" to v.decodedFrameCheckCount,
                            "audioTrack" to v.hasAudioTrack, "warningsAndTimingAudit" to JSONArray(result.warnings),
                            "file" to output.name)
                    }
                    is ExportBackendOutcome.Failure -> error(result.category + ": " + result.message)
                    ExportBackendOutcome.Cancelled -> error("Export cancelled: " + token.reason)
                }
            } finally {
                exportToken = null
                policy.mediaStage.unlock()
            }
        }
    }

    private suspend fun comparativeExports(doc: ProjectDocument, scan: ReplayEvidence) {
        testExport("A native", doc)
        val director = GemmaDirector(context)
        if (!director.installed()) {
            record("B text and C multimodal", "BLOCKED", "The offline E4B model is absent.")
            return
        }
        suspend fun <T> creativeStage(block: suspend (() -> Unit) -> T): T {
            val policy = container.resourcePolicyManager
            check(!policy.exportPending && policy.mediaStage.tryLock())
            try {
                val job = currentCoroutineContext()
                return block {
                    job.ensureActive()
                    val state = policy.policy.value
                    check(!state.lowMemoryPressure && !state.shouldInterruptHeavyBackgroundWork && !policy.exportPending)
                }
            } finally {
                policy.mediaStage.unlock()
            }
        }
        val candidates = stage("Shared reference music and editing evidence") {
            val plan = creativeStage { check -> MontageAudio.creativeCandidates(context, doc, check) }
            plan to json("beats" to plan.beats.size, "guardedJoins" to plan.joins.size)
        } ?: return
        val text = stage("B text-only Gemma decision") {
            val choice = creativeStage { check -> director.choose(doc, candidates, check) }
            val variant = doc.copy(id = doc.id + "-text", gemmaSelection = choice)
            variant to json("returnedValidSelection" to (choice != null),
                "acceptedJoins" to choice?.joins?.size, "acceptedAccents" to choice?.accents?.size,
                "nativeFallback" to (choice == null))
        }
        if (text != null) testExport("B text Gemma", text)
        val compared = stage("C multimodal Gemma decision") {
            val result = creativeStage { check -> container.montageService.multimodal(doc, scan, candidates, check) }
            val variant = result?.copy(id = doc.id + "-multimodal")
            val old = requireNotNull(doc.montagePlan)
            val new = variant?.montagePlan
            val sameCoverage = new == null || old.candidates == new.candidates &&
                old.spans.map { it.eventIds } == new.spans.map { it.eventIds }
            check(sameCoverage) { "Creative variant changed protected events." }
            val joins = variant?.let { Direction.plan(it, candidates.beats).joins }
            Pair(variant, Unit) to json("visionResponseValidated" to (variant != null),
                "proposedClipEdits" to variant?.gemmaCreativePlan?.edits?.size, "sameProtectedEvents" to sameCoverage,
                "changesSourceBounds" to (new != null && old.spans != new.spans),
                "changesNativeGrade" to (new != null && old.grades != new.grades),
                "A ramps" to SniperMotion.ramps(doc).values.toString(),
                "C ramps" to variant?.let { SniperMotion.ramps(it).values.toString() },
                "A alignments" to doc.sniperSync?.alignments?.toString(),
                "C alignments" to variant?.sniperSync?.alignments?.toString(),
                "A joins" to Direction.plan(doc, candidates.beats).joins.toString(), "C joins" to joins?.toString())
        } ?: return
        val directed = compared.first
        if (directed != null) testExport("C multimodal Gemma", directed)
        else record("C multimodal render", "NOT_TESTED", "Vision runtime was unavailable or output failed validation. See trace.")
        record("A/B/C editing quality", "NOT_VERIFIED", "Use the decoded videos and audio at the reported anchors. Check beat error, rate smoothness, contextual cuts, transitions and HUD readability. A valid edit is not a quality result.")
    }

    private suspend fun fixture(label: String, uri: Uri, snd: Boolean, music: MediaAssetRef?, modes: List<AutoMontageMode>,
                                targeted: Boolean = false) {
        val project = "bench-" + UUID.randomUUID().toString()
        try {
            val asset = stage(label + " import") {
                val a = container.mediaImportManager.importMediaUri(project, uri, MediaAssetKind.VIDEO).getOrThrow()
                a to json("durationUs" to a.durationUs, "width" to a.width, "height" to a.height, "fps" to a.frameRate,
                    "rotation" to a.rotationDegrees, "hasAudio" to a.hasAudio, "bytes" to a.sizeBytes)
            } ?: return
            // These are the existing project reference recordings, not a universal HUD placement.
            val profile = if (snd) ReplayHudProfile(1, REPLAY_COUNTER_FIELD,
                HudRegion(1936.0 / 2400, 989.0 / 1080, 2166.0 / 2400, 1020.0 / 1080), 40_000_000L)
            else ReplayHudProfile(1, REPLAY_COUNTER_FIELD)
            val scan = stage(label + " calibrated native scan") {
                val analyzer = checkNotNull(container.ghostGateway.replayAnalyzer)
                val s = analyzer.analyzeCalibrated(project, asset, profile, true) { name, p -> updateStage(label + ": " + name, p) }
                val q = ScanReview.inspect(s)
                val owned = s.ownedPovRanges
                check(if (snd) owned != null else owned == null)
                if (owned != null) check(q.ready.all { c ->
                    owned.ownedAt(c.protectStartTick)?.let { c.protectEndExclusiveTick <= it.endExclusive } == true
                })
                observations.put(json("fixture" to label, "sourceSha256" to s.sourceSha256,
                    "modelSha256" to s.modelSha256, "readyEvents" to JSONArray(q.ready.map {
                        json("before" to it.before, "after" to it.after, "ptsUs" to (it.firstChangedTick / 6L)) }),
                    "ownedRanges" to JSONArray(owned.orEmpty().map { json("startTick" to it.start, "endTick" to it.endExclusive) })))
                s to json("decodedPresentationFrames" to s.framePtsUs.size, "inferenceCalls" to s.diagnostics.inferenceCalls,
                    "inferenceMs" to s.diagnostics.inferenceMs, "decoder" to s.diagnostics.decoder,
                    "hardwareDecoder" to s.diagnostics.hardware, "supported" to q.ready.size,
                    "reviewable" to q.reviewable.size, "conflicts" to q.conflicts.size,
                    "ownedRangeCount" to owned?.size)
            } ?: return
            val queue = ScanReview.inspect(scan)
            val subset = if (targeted) {
                val event = queue.ready.singleOrNull { it.before == 3 && it.after == 4 }
                if (event == null || scan.sourceSha256 != "0c848a62a7b311d973641da53061129200ca72711fa59019c21b5a937c5bf60f") {
                    record("HP Event 4", "BLOCKED", "The source SHA or automatic counter result differs from the reference.")
                    return
                }
                listOfNotNull(event.id, queue.ready.firstOrNull {
                    it.firstChangedTick > event.firstChangedTick + 6 * BeatSync.CLOCK
                }?.id)
            } else null
            accuracy(label, scan, queue.ready)
            if (queue.ready.isEmpty()) {
                record(label + " automatic highlights", "FAIL", "Zero automatically supported highlights. No manual confirmations used.")
                modes.forEach { record(label + " " + it.label, "BLOCKED", "No reliable automatic anchors.") }
                return
            }
            record(label + " automatic highlights", "EXECUTED", queue.ready.size.toString() + " automatic anchors; accuracy reported separately.")
            if (snd) record("SnD spectator exclusion accuracy", "NOT_TESTED", "Internal containment checked; independent full ownership labels required.")
            for (mode in modes) {
                val tag = label + " " + mode.name
                val doc = stage(tag + " montage planning") {
                    val draft = ProjectDocument(id = project, name = tag, type = ProjectType.MONTAGE,
                        assets = listOf(asset) + listOfNotNull(music),
                        autoConfig = AutoStudioConfig(targetDurationUs = 0L, musicAssetId = music?.id,
                            musicLabel = music?.displayName ?: "No Music", mode = mode))
                    val result = container.montageService.resolve(draft, scan,
                        review = ScanReviewDecision(diagnosticSubset = subset)) { updateStage(tag + ": " + it) }
                    val impacts = result.sniperVisualImpacts.size
                    val alignments = result.sniperSync?.alignments?.count { it.cueTick != null } ?: 0
                    val ramps = SniperMotion.ramps(result).size
                    File(checkNotNull(folder), tag.replace(' ', '_') + "-plan.json").writeText(
                        kotlinx.serialization.json.Json.encodeToString(ProjectDocument.serializer(), result))
                    result to json("clips" to result.videoClips.size, "durationUs" to result.totalDurationUs,
                        "verifiedImpacts" to impacts, "alignedShots" to alignments, "plannedRamps" to ramps,
                        "gemmaModelInstalled" to container.montageService.gemmaInstalled(),
                        "gemmaSelectionPresent" to (result.gemmaSelection != null),
                        "small0SavedPeakCount" to result.sniperMusicPeaks?.size,
                        "nonNeutralGradeClips" to result.videoClips.count { !it.colorGrade.isNeutral })
                } ?: continue
                if (mode == AutoMontageMode.SNIPER) {
                    val reference = subset?.firstOrNull()?.let { id -> doc.sniperVisualImpacts.firstOrNull { it.eventId == id } }
                    val impactStatus = if (!targeted) "NOT_VERIFIED" else if (reference?.let {
                            kotlin.math.abs(it.sourceTick - 258_223_866L) <= 81_000L &&
                                it.acousticTick?.let { t -> kotlin.math.abs(t - 257_738_875L) <= 30_000L } == true
                        } == true) "PASS" else "FAIL"
                    record(tag + " impact qualification", impactStatus,
                        "Verified impacts: ${doc.sniperVisualImpacts.size}. Reference acoustic and visual ticks: ${reference?.acousticTick}, ${reference?.sourceTick}.")
                    record(tag + " encoded shot-to-beat accuracy", "NOT_VERIFIED", "Compare decoded AAC against the source attack and matched beat.")
                }
                if (!targeted) record(tag + " Gemma contribution", "NOT_VERIFIED",
                    "Accepted model choices: ${doc.gemmaSelection?.let { it.joins.size + it.accents.size } ?: 0}. Editing quality requires a paired comparison.")
                record(tag + " automatic grading", "NOT_VERIFIED",
                    "Graded clips: ${doc.videoClips.count { !it.colorGrade.isNeutral }}. Compare decoded footage and source.")
                stage(tag + " snapshot and encoding revision") {
                    container.storageManager.writeVerifiedDocumentSnapshot(doc).getOrThrow()
                    val read = container.storageManager.readDocumentFromFile(container.storageManager.currentDocFile(doc.id).absolutePath)
                    check(read == doc)
                    val revised = doc.withExportSettings(doc.exportSettings.copy(bitratePreset = BitratePreset.MEDIUM), doc.aspectRatio)
                    check(revised.hasPinnedMontage && revised.videoClips == doc.videoClips && revised.audioClips == doc.audioClips &&
                        revised.gemmaSelection == doc.gemmaSelection && revised.sniperSync == doc.sniperSync)
                    Unit to json("roundTrip" to true, "encodingRevisionPreserved" to true)
                }
                val mixHolder = stage(tag + " preview mix") {
                    val mix = container.montageService.previewMix(doc) { name, progress -> updateStage(tag + ": " + name, progress) }
                    Pair(mix, Unit) to json("wavBytes" to mix?.file?.length(), "creativeEffectPrepared" to (mix?.effect != null))
                }
                if (mixHolder != null) {
                    try { stage(tag + " playback and seek") { Unit to testPreview(doc, mixHolder.first) } }
                    finally { mixHolder.first?.delete() }
                } else record(tag + " playback", "BLOCKED", "Preview mix failed.")
                if (targeted && mode == AutoMontageMode.SNIPER) comparativeExports(doc, scan)
                else testExport(tag + " landscape", doc)
                if (!targeted && !snd && mode == AutoMontageMode.NORMAL) {
                    for (ratio in listOf(AspectRatio.RATIO_9_16, AspectRatio.RATIO_1_1)) {
                        val variant = doc.withExportSettings(doc.exportSettings.copy(aspectRatio = ratio), doc.aspectRatio)
                        if (variant.hasPinnedMontage && variant.videoClips == doc.videoClips)
                            testExport(tag + " " + ratio.name, variant)
                        else record(tag + " " + ratio.name, "FAIL", "Output settings invalidated creative revision.")
                    }
                }
            }
        } finally {
            withContext(NonCancellable) { container.storageManager.deleteProjectPrivateData(project) }
        }
    }

    suspend fun run(inputs: BenchInputs) = withContext(Dispatchers.IO) {
        check(!_ui.value.running)
        check(inputs.hp != null || inputs.snd != null)
        val dir = File(base, "run-" + UUID.randomUUID()).apply { mkdirs() }
        folder = dir
        while (records.length() > 0) records.remove(records.length() - 1)
        while (observations.length() > 0) observations.remove(observations.length() - 1)
        truth = null; peakPssKb = 0; peakJavaBytes = 0; minBattery = 100; thermal = mutableSetOf()
        cancelled = false; runStarted = SystemClock.elapsedRealtime(); cpuStarted = android.os.Process.getElapsedCpuTime()
        phase = "running"
        BenchmarkTrace.begin()
        _ui.value = BenchUi(running = true, stage = "Starting", folder = dir)
        val musicProject = "bench-music-" + UUID.randomUUID().toString()
        try {
            coroutineScope {
                val monitor = launch { while (isActive) { sample(); delay(2000) } }
                try {
                    persist()
                    if (inputs.truth != null) stage("Import independent truth") {
                        val stream = checkNotNull(context.contentResolver.openInputStream(inputs.truth))
                        val content = stream.bufferedReader().use { it.readText() }
                        truth = JSONObject(content).getJSONArray("fixtures")
                        Unit to json("labelledSources" to truth!!.length())
                    }
                    if (inputs.gemma != null) stage("Install Gemma in diagnostics app") {
                        container.montageService.installGemma(inputs.gemma)
                        check(container.montageService.gemmaInstalled())
                        Unit to json("modelInstalled" to true)
                    }
                    if (!container.montageService.gemmaInstalled()) record("Gemma model", "NOT_TESTED", "Not installed in the separate diagnostics application.")
                    val music = inputs.music?.let { uri -> stage("Import music") {
                        val a = container.mediaImportManager.importMediaUri(musicProject, uri, MediaAssetKind.AUDIO).getOrThrow()
                        a to json("durationUs" to a.durationUs)
                    } }
                    if (music == null) record("Music and beat alignment input", "NOT_TESTED", "No imported soundtrack.")
                    if (inputs.targeted) {
                        fixture("HP", requireNotNull(inputs.hp), false, music, listOf(AutoMontageMode.SNIPER), targeted = true)
                        phase = "completed"
                        return@coroutineScope
                    }
                    inputs.hp?.let { fixture("HP", it, false, music, listOf(AutoMontageMode.NORMAL, AutoMontageMode.SNIPER)) }
                        ?: record("Hardpoint fixture", "NOT_TESTED", "Not selected.")
                    inputs.snd?.let { fixture("SnD", it, true, music, listOf(AutoMontageMode.NORMAL, AutoMontageMode.SNIPER)) }
                        ?: record("SnD fixture", "NOT_TESTED", "Not selected.")
                    record("LifeGuard and DamageGuard", "NOT_TESTED", "Gated research components remain disabled.")
                    record("Pro Studio individual tools and navigation", "NOT_TESTED", "Separate native UI instrumentation required; snapshot and revision checks above are not UI acceptance.")
                    record("Visual editing quality and A/V beat accuracy", "NOT_TESTED", "Decoded output inspection and independently labelled timing required.")
                    record("Small0 runtime", "SEE_TRACE", "Each mix stage reports fresh inference, cached results, fallback and DSP beat analysis. Missing trace means not exercised.")
                    record("Creative effects and speed ramps", "SEE_TRACE", "Nonzero rendered GHOST shader frames and non-unit speed-provider calls are counted. A decoded frame oracle is still required for visual and timing correctness.")
                    phase = "completed"
                } finally { monitor.cancelAndJoin() }
            }
        } catch (e: CancellationException) { cancelled = true; phase = "cancelled"; throw e }
        catch (e: Exception) { phase = "failed"; record("Runner", "FAIL", e.message ?: e.javaClass.simpleName,
            metrics = json("exception" to e.stackTraceToString(), "runtimeTrace" to BenchmarkTrace.drain())) }
        finally {
            withContext(NonCancellable) {
                container.storageManager.deleteProjectPrivateData(musicProject)
                sample()
                BenchmarkTrace.end()
                try { persist() } finally { _ui.value = _ui.value.copy(running = false, stage = phase, progress = null) }
            }
        }
    }

    suspend fun saveReport(uri: Uri, includeVideos: Boolean) = withContext(Dispatchers.IO) {
        check(!_ui.value.running)
        val dir = checkNotNull(_ui.value.folder)
        val stream = checkNotNull(context.contentResolver.openOutputStream(uri, "w"))
        ZipOutputStream(stream.buffered()).use { zip ->
            dir.listFiles().orEmpty().filter { it.isFile && !it.name.contains(".partial") &&
                (it.extension == "json" || includeVideos && it.extension == "mp4") }.sortedBy { it.name }.forEach { f ->
                zip.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
    }
}
