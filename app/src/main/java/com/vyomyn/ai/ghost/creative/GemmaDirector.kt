package com.vyomyn.ai.ghost.creative

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import com.vyomyn.ai.feature.diagnostics.BenchmarkTrace
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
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
        require(dir.usableSpace > MAX_BYTES + 256L * 1024 * 1024) { "Free at least 4.5 GB before importing E4B." }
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

    private suspend fun infer(prompt: String, check: () -> Unit): String? {
        if (!installed() || !enoughMemory()) {
            BenchmarkTrace.hit("Gemma.skipped", if (!installed()) "model absent" else "memory gate")
            return null
        }
        // Only retry on a recoverable runtime/initialization error; never swallow cancellation.
        for (backend in listOf(Backend.GPU(), Backend.CPU())) {
            check()
            if (!enoughMemory()) return null
            try {
                val result = withTimeoutOrNull(150_000L) {
                    Engine(EngineConfig(modelPath = model.absolutePath, backend = backend,
                        maxNumTokens = 4096, cacheDir = context.cacheDir.absolutePath)).use { engine ->
                        engine.initialize()
                        BenchmarkTrace.hit("Gemma.initialized", backend.javaClass.simpleName)
                        check()
                        engine.createConversation().use { conversation ->
                            val text = StringBuilder()
                            conversation.sendMessageAsync(prompt).collect { message ->
                                check()
                                text.append(message.toString())
                                require(text.length <= 4096) { "Creative response exceeded limit." }
                            }
                            text.toString()
                        }
                    }
                }
                BenchmarkTrace.hit(if (result != null) "Gemma.inference.completed" else "Gemma.inference.timeout", backend.javaClass.simpleName)
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BenchmarkTrace.hit("Gemma.inference.failed", e.javaClass.simpleName)
                check()
            } catch (e: LinkageError) {
                BenchmarkTrace.hit("Gemma.inference.failed", e.javaClass.simpleName)
                return null
            }
        }
        return null
    }

    suspend fun choose(doc: ProjectDocument, candidates: Direction.Plan, check: () -> Unit): GemmaSelection? {
        val plan = requireNotNull(doc.montagePlan)
        if (doc.sniperSync?.version == 1 || !installed()) return null
        val joins = candidates.joins.take(48)
        val accents = candidates.accents.take(64 - joins.size)
        val options = joins.map { "pan at ${it.us / 1000}ms" } +
            accents.map { "${it.kind} at ${it.us / 1000}ms, strength ${it.strength}" }
        if (options.isEmpty()) { BenchmarkTrace.hit("Gemma.skipped.noCandidates"); return null }
        val prefs = context.getSharedPreferences("ghost_gemma_history_v1", Context.MODE_PRIVATE)
        val recent = prefs.getString("last", "none").orEmpty().take(1024)
        val clipSummary = plan.spans.take(64).mapIndexed { i, s ->
            "clip $i: ${(s.endExclusive-s.start)/6000}ms, ${s.eventIds.size} kill candidates"
        }.joinToString("; ")
        val prompt = """
            You are GHOST, a creative editor of CODM gameplay montages.
            Select a tasteful subset of the native safe effects below. Use pacing and kill density.
            Avoid repeated patterns from the previous montage. Prefer variety and clean gameplay.
            Effects are optional; choose none if that is better. Do not invent any option or change footage.
            Total montage: ${doc.totalDurationUs/1000}ms. Music: ${if (doc.audioClips.isEmpty()) "none" else "present"}.
            Clip evidence: $clipSummary
            Previous edit choices: $recent
            Allowed IDs:
            ${options.mapIndexed { index, label -> "$index: $label" }.joinToString("\n")}
            Respond with only a JSON object {"ids":[0,2]} using the allowed IDs, or {"ids":[]}.
        """.trimIndent()
        val selected = GemmaContract.parse(infer(prompt, check) ?: return null, options.size) ?: return null
        check()
        BenchmarkTrace.hit("Gemma.selection.accepted", "selected=" + selected.size)
        val result = GemmaSelection(doc.revision, plan.evidenceSha256, MODEL_SHA,
            selected.filter { it < joins.size }.map { joins[it].us },
            selected.filter { it >= joins.size }.map { accents[it-joins.size] }
                .map { GemmaAccentKey(it.us, it.kind) })
        prefs.edit().putString("last", selected.joinToString("; ") { options[it] }.take(1024)).apply()
        return result
    }
}
