package com.vyomyn.ai.ghost.edit

import android.content.Context
import android.net.Uri
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.detectSniperImpacts
import com.vyomyn.ai.ghost.verifyReplay
import com.vyomyn.ai.ghost.sniper.SniperRequest
import com.vyomyn.ai.ghost.sniper.SniperSync
import com.vyomyn.ai.media.audio.MontageAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** The scanner owns decoding. Only immutable evidence crosses this boundary. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class MontageService(
    private val context: Context,
    private val storage: ProjectStorageManager,
    private val policy: ResourcePolicyManager
) {
    private val gemma = com.vyomyn.ai.ghost.creative.GemmaDirector(context)
    fun gemmaInstalled() = gemma.installed()
    suspend fun installGemma(uri: Uri) {
        check(!policy.exportPending && policy.mediaStage.tryLock()) { "Media processing is busy." }
        try { gemma.install(uri) } finally { policy.mediaStage.unlock() }
    }

    data class Preview(val file: File, val effect: androidx.media3.common.Effect?) {
        fun delete() = file.delete()
        fun exists() = file.exists()
    }

    suspend fun previewMix(doc: ProjectDocument): Preview? {
        if (!com.vyomyn.ai.media.audio.MontageAudio.active(doc)) return null
        var effect: androidx.media3.common.Effect? = null
        val output = File.createTempFile("ghost-preview-", ".wav", context.cacheDir)
        try {
            withContext(Dispatchers.IO) {
                check(!policy.exportPending && policy.mediaStage.tryLock()) { "Media processing is busy." }
                val job = coroutineContext
                try {
                    check(!policy.lowExportMemory()) { "Low memory. Try again later." }
                    com.vyomyn.ai.media.audio.MontageAudio.render(context,doc,output,{ effect = it }) {
                        job.ensureActive()
                        val state = policy.policy.value
                        check(!policy.exportPending && !state.shouldInterruptHeavyBackgroundWork &&
                            !state.lowMemoryPressure) { "Audio planning stopped for device protection." }
                    }
                } finally {
                    policy.mediaStage.unlock()
                }
            }
            return Preview(output,effect)
        } catch (t: Throwable) {
            output.delete()
            throw t
        }
    }

    private fun digest(stream: InputStream, check: () -> Unit): String = stream.use {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        while (true) {
            check()
            val n = it.read(buffer)
            if (n < 0) break
            sha.update(buffer, 0, n)
        }
        sha.digest().joinToString("") { b -> "%02x".format(b) }
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun resolve(doc: ProjectDocument, fresh: ReplayEvidence? = null,
                        sniper: SniperRequest? = null): ProjectDocument =
        withContext(Dispatchers.IO) {
            check(!policy.exportPending && policy.mediaStage.tryLock()) { "Wait for media processing to finish." }
            try {
                val job = coroutineContext
                fun checkpoint() {
                    job.ensureActive()
                    val state = policy.policy.value
                    check(!state.shouldInterruptHeavyBackgroundWork && !policy.exportPending &&
                        (sniper == null || !state.lowMemoryPressure)) {
                        "Planning stopped for device protection or another export."
                    }
                }
                checkpoint()
                check(!policy.lowExportMemory() && storage.hasEnoughStorage(8L * 1024 * 1024)) {
                    "Insufficient memory or storage for planning."
                }
                val video = doc.assets.single { it.kind == MediaAssetKind.VIDEO }
                val saved = doc.montagePlan
                val source = fresh?.sourceSha256 ?: requireNotNull(saved).sourceSha256
                require(source.matches(Regex("[a-f0-9]{64}")) && !video.isMissing)
                val file = File(storage.projectDir(doc.id), "ghost-adaptive-$source.json")
                val evidenceHash = digest(file.inputStream(), ::checkpoint)
                fun verifySource() {
                    val input = video.managedCopyPath?.let { File(it).inputStream() }
                        ?: checkNotNull(context.contentResolver.openInputStream(Uri.parse(video.uriString)))
                    require(digest(input, ::checkpoint) == source) { "Source changed. Reimport this recording." }
                }
                if (fresh == null) {
                    require(saved?.evidenceSha256 == evidenceHash) { "Evidence changed. Reanalyze this recording." }
                    verifySource()
                }
                val evidence = fresh ?: file.inputStream().buffered().use { Json.decodeFromStream<ReplayEvidence>(it) }
                verifyReplay(evidence)
                val plan = EditNet.fromScan(video.id, source, evidenceHash, evidence,
                    if (fresh == null) requireNotNull(doc.pinnedMontageRevision) else doc.revision + 1, ::checkpoint)
                checkpoint()
                fun presentationTicks() = LongArray(evidence.framePtsUs.size + 1) { index ->
                    evidence.framePtsUs.getOrElse(index) { evidence.durationUs } * 6L
                }
                if (fresh != null || sniper != null) {
                    val baseline = if (fresh != null) plan else {
                        require(doc.sniperSync == null) { "Start from a validated Normal Montage." }
                        EditNet.verifyTimeline(doc, plan)
                        plan.copy(revision = doc.revision + 1)
                    }
                    if (sniper == null) {
                        val original = EditNet.assemble(doc, baseline)
                        if (!gemma.installed()) return@withContext original
                        val selection = try {
                            val candidates = MontageAudio.creativeCandidates(context, original, ::checkpoint)
                            gemma.choose(original, candidates) {
                                checkpoint()
                                check(!policy.policy.value.lowMemoryPressure) { "Creative inference stopped for memory protection." }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            checkpoint()
                            null
                        }
                        return@withContext original.copy(gemmaSelection = selection)
                    }
                    val pts = presentationTicks()
                    val original = EditNet.assemble(doc, baseline)
                    SniperSync.validateRequest(baseline, pts, sniper)
                    val request = if (sniper.impacts.isEmpty()) {
                        val automatic = detectSniperImpacts(context, video, baseline, pts, ::checkpoint)
                        if (automatic.isNotEmpty()) verifySource()
                        sniper.copy(impacts = automatic)
                    } else sniper
                    val decision = MontageAudio.prepareSniper(context, original, pts, request, ::checkpoint)
                    val adjusted = SniperSync.apply(baseline, pts, decision.plan)
                    val result = EditNet.assemble(doc, adjusted).copy(sniperSync = decision.plan, sniperMusicPeaks = decision.musicPeaks)
                    EditNet.verifyTimeline(result, adjusted)
                    result
                } else {
                    val expected = doc.sniperSync?.let { SniperSync.apply(plan, presentationTicks(), it) } ?: plan
                    EditNet.verifyTimeline(doc, expected)
                    doc
                }
            } finally {
                policy.mediaStage.unlock()
            }
        }
}
