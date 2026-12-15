package com.vyomyn.ai.ghost.creative

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import com.vyomyn.ai.feature.diagnostics.BenchmarkTrace
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ThinkingConfig
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.readGemmaFrames
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.vyomyn.ai.domain.model.AutoMontageMode
import com.vyomyn.ai.domain.model.ProjectDocument
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

internal class GemmaDirector(private val context: Context) {
    companion object {
        // Published standard Android-compatible E4B artifact, not the web/GPU-only variant.
        const val MODEL_SHA = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0"
        private const val MAX_BYTES = 4_200_000_000L
    }

    private val dir = File(context.filesDir, "ghost/gemma")
    private val model get() = File(dir, "gemma-4-E4B-it.litertlm")
    fun installed() = model.isFile && model.length() in 3_000_000_000L..MAX_BYTES

    suspend fun install(uri: Uri) = withContext(Dispatchers.IO) {
        check(dir.exists() || dir.mkdirs())
        require(StatFs(dir.absolutePath).availableBytes > MAX_BYTES + 256L * 1024 * 1024) {
            "Free at least 4.5 GB before importing E4B."
        }
        val tmp = File.createTempFile("e4b-", ".partial", dir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val job = coroutineContext
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        job.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        total += n
                        require(total <= MAX_BYTES) { "Unsupported model size." }
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            require(hash == MODEL_SHA) { "Model checksum differs from the supported official Gemma 4 E4B file." }
            job.ensureActive()
            Files.move(tmp.toPath(), model.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
        Unit
    }

    private fun enoughMemory(): Boolean {
        val info = ActivityManager.MemoryInfo()
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        manager.getMemoryInfo(info)
        return !info.lowMemory && info.availMem >= 4L * 1024 * 1024 * 1024
    }

    private data class Inference(val raw: String?, val backend: String?, val reason: String? = null,
                                 val generationMs: Long? = null)

    private suspend fun infer(prompt: String, check: () -> Unit): Inference {
        if (!installed() || !enoughMemory()) {
            val reason = if (!installed()) "model-absent" else "memory-gate"
            BenchmarkTrace.hit("Gemma.skipped", reason)
            return Inference(null, null, reason)
        }
        // Only retry on a recoverable runtime/initialization error; never swallow cancellation.
        var lastFailure = "inference-failed"
        for (backend in listOf(Backend.GPU(), Backend.CPU())) {
            check()
            if (!enoughMemory()) return Inference(null, null, "memory-gate")
            try {
                val result = withTimeoutOrNull(150_000L) {
                    Engine(EngineConfig(modelPath = model.absolutePath, backend = backend,
                        maxNumTokens = 4096, cacheDir = context.cacheDir.absolutePath)).use { engine ->
                        engine.initialize()
                        BenchmarkTrace.hit("Gemma.initialized", backend.javaClass.simpleName)
                        check()
                        engine.createConversation().use { conversation ->
                            val text = StringBuilder()
                            val start = SystemClock.elapsedRealtime()
                            conversation.sendMessageAsync(prompt).collect { message ->
                                check()
                                text.append(message.toString())
                                require(text.length <= 4096) { "Creative response exceeded limit." }
                            }
                            Inference(text.toString(), backend.javaClass.simpleName,
                                generationMs = SystemClock.elapsedRealtime() - start)
                        }
                    }
                }
                BenchmarkTrace.hit(if (result != null) "Gemma.inference.completed" else "Gemma.inference.timeout", backend.javaClass.simpleName)
                return result ?: Inference(null, backend.javaClass.simpleName, "timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e.javaClass.simpleName
                BenchmarkTrace.hit("Gemma.inference.failed", lastFailure)
                check()
            } catch (e: LinkageError) {
                BenchmarkTrace.hit("Gemma.inference.failed", e.javaClass.simpleName)
                return Inference(null, backend.javaClass.simpleName, e.javaClass.simpleName)
            }
        }
        return Inference(null, null, lastFailure)
    }

    suspend fun storyboard(doc: ProjectDocument, scan: ReplayEvidence, direction: Direction.Plan,
                           check: () -> Unit): GemmaCreativePlan? {
        if (!installed() || !enoughMemory()) {
            BenchmarkTrace.hit("Gemma.multimodal.unavailable", if (installed()) "memory-gate" else "model-absent")
            return null
        }
        val timeline = requireNotNull(doc.montagePlan)
        require(timeline.sourceSha256 == scan.sourceSha256)
        val source = doc.assets.single { it.id == timeline.assetId }
        val requests = GemmaStoryboard.frames(doc, scan.framePtsUs)
        if (requests.size < 2) {
            BenchmarkTrace.hit("Gemma.multimodal.unavailable", "insufficient-presentation-frames")
            return null
        }
        val images = readGemmaFrames(context, source, requests, check)
        val offered = images.map { it.frame.clip }.toSet()
        val prompt = GemmaStoryboard.prompt(doc, scan, direction, images)
        val contents = Contents.of(buildList {
            add(Content.Text(prompt))
            for ((frame, bytes) in images) {
                add(Content.Text("Clip ${frame.clip}, source ${frame.ptsUs} us, ${frame.role}."))
                add(Content.ImageBytes(bytes))
            }
        })
        val wall = SystemClock.elapsedRealtime()
        val result = withTimeoutOrNull(135_000L) {
            var last: Inference = Inference(null, null, "unavailable")
            for ((backend, vision) in listOf(Backend.GPU() to Backend.GPU(), Backend.CPU() to Backend.CPU())) {
                check()
                if (!enoughMemory()) return@withTimeoutOrNull Inference(null, null, "memory-gate")
                val name = "${backend.javaClass.simpleName}/${vision.javaClass.simpleName}"
                try {
                    Engine(EngineConfig(modelPath = model.absolutePath, backend = backend, visionBackend = vision,
                        maxNumTokens = 4096, maxNumImages = images.size, cacheDir = context.cacheDir.absolutePath)).use { engine ->
                        engine.initialize()
                        BenchmarkTrace.hit("Gemma.multimodal.initialized", name)
                        engine.createConversation().use { conversation ->
                            val text = StringBuilder()
                            val start = SystemClock.elapsedRealtime()
                            conversation.sendMessageAsync(contents, maxOutputToken = 448,
                                thinkingConfig = ThinkingConfig(enableThinking = false)).collect { message ->
                                check()
                                text.append(message.toString())
                                require(text.length <= 4096) { "Creative response exceeded limit." }
                            }
                            return@withTimeoutOrNull Inference(text.toString(), name, generationMs = SystemClock.elapsedRealtime() - start)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    last = Inference(null, name, e.javaClass.simpleName)
                    BenchmarkTrace.hit("Gemma.multimodal.failed", e.javaClass.simpleName)
                } catch (e: LinkageError) {
                    return@withTimeoutOrNull Inference(null, name, e.javaClass.simpleName)
                }
            }
            last
        } ?: Inference(null, null, "timeout")
        val proposed = result.raw?.let { GemmaCreativeContract.parse(it, offered) }
        BenchmarkTrace.detail("Gemma.multimodal", JSONObject()
            .put("inputModality", "timestamped images and text")
            .put("frameCount", images.size)
            .put("framePtsUs", JSONArray(images.map { it.frame.ptsUs }))
            .put("bytes", images.sumOf { it.jpeg.size })
            .put("backend", result.backend ?: JSONObject.NULL)
            .put("generationMs", result.generationMs ?: JSONObject.NULL)
            .put("elapsedMs", SystemClock.elapsedRealtime() - wall)
            .put("prompt", prompt)
            .put("response", result.raw ?: JSONObject.NULL)
            .put("result", result.reason ?: if (proposed == null) "invalid-contract" else if (proposed.isEmpty()) "abstained" else "proposed"))
        return proposed?.takeIf { it.isNotEmpty() }?.let { GemmaCreativeContract.bound(timeline, it) }
    }

    suspend fun evaluate(scenario: GemmaScenario, check: () -> Unit): GemmaContract.Decision {
        val offered = scenario.safe.take(48)
        val prompt = scenario.prompt(offered)
        val start = SystemClock.elapsedRealtime()
        val result = if (offered.isEmpty()) Inference(null, null, "no-candidates") else infer(prompt, check)
        val decision = result.raw?.let { GemmaContract.inspect(it, offered.size) }
            ?: GemmaContract.Decision(rejection = result.reason)
        check()
        if (decision.ids != null) BenchmarkTrace.hit("Gemma.selection.accepted", "selected=" + decision.ids.size)
        else BenchmarkTrace.hit("Gemma.selection.rejected", decision.rejection.orEmpty())
        if (BenchmarkTrace.enabled) BenchmarkTrace.detail("Gemma.evaluation", JSONObject()
            .put("scenario", scenario.name)
            .put("expected", scenario.evaluation ?: JSONObject.NULL)
            .put("inputModality", "text only")
            .put("candidatesBeforeFiltering", JSONArray(scenario.safe.map { it.description() } + scenario.excluded))
            .put("guardRejectedCandidates", JSONArray(scenario.excluded))
            .put("candidatesAfterFiltering", JSONArray(offered.map { it.description() }))
            .put("prompt", prompt)
            .put("rawResponse", result.raw ?: JSONObject.NULL)
            .put("backend", result.backend ?: JSONObject.NULL)
            .put("elapsedMs", SystemClock.elapsedRealtime() - start)
            .put("generationMs", result.generationMs ?: JSONObject.NULL)
            .put("acceptedIds", decision.ids?.let { JSONArray(it) } ?: JSONObject.NULL)
            .put("acceptedDescriptions", decision.ids?.map { offered[it].description() }?.let { JSONArray(it) } ?: JSONObject.NULL)
            .put("rejection", decision.rejection ?: JSONObject.NULL))
        return decision
    }

    suspend fun choose(doc: ProjectDocument, candidates: Direction.Plan, check: () -> Unit): GemmaSelection? {
        val plan = requireNotNull(doc.montagePlan)
        if (doc.sniperSync?.version == 1 || !installed()) return null
        val impacts = doc.sniperVisualImpacts.associateBy { it.eventId }
        val events = plan.candidates.associateBy { it.id }
        fun cue(timeUs: Long): String {
            val nearest = candidates.beats.minByOrNull { abs(it.sec * 1_000_000 - timeUs) }
                ?: return "No beat detected."
            val difference = (nearest.sec * 1000).toLong() - timeUs / 1000
            return "Nearest ${nearest.kind} is ${abs(difference)} ms ${if (difference < 0) "earlier" else "later"}."
        }
        val cuts = doc.videoClips.drop(1).map { it.timelineStartUs }
        val joins = candidates.joins
        val accents = if (doc.autoConfig.mode == AutoMontageMode.SNIPER) emptyList() else candidates.accents
        val choices = joins.map { join ->
            val index = cuts.binarySearch(join.us) + 1
            val before = plan.spans[index - 1]
            val after = plan.spans[index]
            CreativeCandidate(if (join.us in candidates.scopeJoins) "scope aperture and pan" else "horizontal pan",
                join.us / 1000, "Joins clips $index and ${index + 1}, with ${before.eventIds.size} then ${after.eventIds.size} counter events. ${cue(join.us)}")
        } + accents.map { accent ->
            CreativeCandidate(when (accent.kind) {
                "open" -> "opening title"
                "close" -> "closing title"
                else -> "drop shutter"
            }, accent.us / 1000, "Safe window ${accent.start / 1000}–${accent.end / 1000} ms. ${cue(accent.us)}")
        }
        if (choices.isEmpty()) {
            BenchmarkTrace.hit("Gemma.skipped.noCandidates")
            return null
        }
        val offered = choices.indices.sortedWith(compareByDescending<Int> {
            val time = choices[it].timeMs
            when {
                it >= joins.size -> 2
                joins[it].us in candidates.scopeJoins -> 2
                candidates.beats.any { beat -> beat.kind != "beat" && abs(beat.sec * 1000 - time) <= 100 } -> 1
                else -> 0
            }
        }.thenBy { choices[it].timeMs })
        val relevant = if (plan.spans.size <= 32) plan.spans.indices.toList() else
            offered.take(48).map { id -> cuts.count { it / 1000 <= choices[id].timeMs } }
                .flatMap { listOf((it - 1).coerceAtLeast(0), it) }.distinct().take(32).sorted()
        val clips = relevant.map { i ->
            val span = plan.spans[i]
            val clip = doc.videoClips[i]
            val times = span.eventIds.take(8).joinToString { id ->
                val hit = impacts[id]
                val event = events.getValue(id)
                val t = clip.timelineStartUs / 1000 + ((hit?.beatTick ?: event.firstChangedTick) - span.start) / 6000
                if (hit != null) "verified shot $t ms" else if (event.reviewRequired) "review event $t ms" else "counter increment $t ms"
            }
            "Clip ${i + 1}: ${clip.timelineStartUs / 1000}–${clip.timelineEndUs / 1000} ms. $times."
        }
        val safeJoins = joins.map { it.us }.toSet()
        val excluded = if (BenchmarkTrace.enabled) cuts.filterNot { it in safeJoins }
            .map { "Join at ${it / 1000} ms excluded by native source, protection, or transition guards." } else emptyList()
        val scenario = GemmaScenario("hybrid", "${doc.autoConfig.mode} montage, ${doc.totalDurationUs / 1000} ms. " +
            "${candidates.beats.size} mapped music cues, ${impacts.size} verified shots.", clips, offered.map { choices[it] }, excluded)
        val selected = evaluate(scenario, check).ids ?: return null
        val indices = selected.map { offered[it] }
        return GemmaSelection(doc.revision, plan.evidenceSha256, MODEL_SHA,
            indices.filter { it < joins.size }.map { joins[it].us }.sorted(),
            indices.filter { it >= joins.size }.map { accents[it-joins.size] }
                .map { GemmaAccentKey(it.us, it.kind) }.sortedBy { it.us }, version = 2)
    }
}
