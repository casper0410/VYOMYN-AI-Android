package com.vyomyn.ai.ghost.edit

import android.content.Context
import android.net.Uri
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.domain.model.*
import com.vyomyn.ai.ghost.api.ReplayEvidence
import com.vyomyn.ai.ghost.beat.BeatSync
import com.vyomyn.ai.ghost.creative.Direction
import com.vyomyn.ai.ghost.creative.GemmaDirector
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
    private val gemma = GemmaDirector(context)
    fun gemmaInstalled() = gemma.installed()
    suspend fun installGemma(uri: Uri) {
        check(!policy.exportPending && policy.mediaStage.tryLock()) { "Media processing is busy." }
        try { gemma.install(uri) } finally { policy.mediaStage.unlock() }
    }

    data class Preview(val file: File, val effect: androidx.media3.common.Effect?) {
        fun delete() = file.delete()
        fun exists() = file.exists()
    }

    suspend fun previewMix(doc: ProjectDocument, progress: (String, Float?) -> Unit = { _, _ -> }): Preview? {
        if (!com.vyomyn.ai.media.audio.MontageAudio.active(doc)) return null
        var effect: androidx.media3.common.Effect? = null
        val output = File.createTempFile("ghost-preview-", ".wav", context.cacheDir)
        try {
            withContext(Dispatchers.IO) {
                check(!policy.exportPending && policy.mediaStage.tryLock()) { "Media processing is busy." }
                val job = coroutineContext
                try {
                    check(!policy.lowExportMemory()) { "Low memory. Try again later." }
                    com.vyomyn.ai.media.audio.MontageAudio.render(context, doc, output, { effect = it }, progress) {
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

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun readScan(projectId: String, sourceSha: String): ReplayEvidence = withContext(Dispatchers.IO) {
        require(projectId.matches(Regex("[A-Za-z0-9_-]+")) && sourceSha.matches(Regex("[a-f0-9]{64}")))
        File(storage.projectDir(projectId), "ghost-adaptive-$sourceSha.json").inputStream().buffered().use { input ->
            Json.decodeFromStream<ReplayEvidence>(input).also {
                check(it.sourceSha256 == sourceSha)
                verifyReplay(it)
            }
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
                        sniper: SniperRequest? = null, review: ScanReviewDecision? = null,
                        useGemma: Boolean = true,
                        stage: (String) -> Unit = {}): ProjectDocument =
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
                val scanReview = if (fresh == null) saved?.scanReview else review ?: ScanReviewDecision()
                val plan = EditNet.fromScan(video.id, source, evidenceHash, evidence,
                    if (fresh == null) requireNotNull(doc.pinnedMontageRevision) else doc.revision + 1,
                    scanReview, doc.autoConfig.mode, if (fresh == null) doc.sniperVisualImpacts else emptyList(), ::checkpoint)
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
                    suspend fun direct(montage: ProjectDocument, cues: List<BeatSync.Cue>? = null): ProjectDocument {
                        if (!useGemma || !gemma.installed()) return montage
                        val selection = try {
                            stage("Checking music and preparing creative options")
                            val candidates = cues?.let { Direction.plan(montage, it, allSafeJoins = true) }
                                ?: MontageAudio.creativeCandidates(context, montage, ::checkpoint)
                            stage("Selecting effects with Gemma")
                            gemma.choose(montage, candidates) {
                                checkpoint()
                                check(!policy.policy.value.lowMemoryPressure) { "Creative inference stopped for memory protection." }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (error: Exception) {
                            checkpoint()
                            android.util.Log.w("GhostDirector", "Using native creative planning", error)
                            null
                        }
                        return montage.copy(gemmaSelection = selection)
                    }
                    val original = EditNet.assemble(doc, baseline)
                    val automaticEligible = video.hasAudio && !policy.policy.value.lowMemoryPressure
                    if (sniper == null && (doc.autoConfig.mode != AutoMontageMode.SNIPER || !automaticEligible))
                        return@withContext direct(original)
                    val pts = presentationTicks()
                    val requested = sniper ?: SniperRequest(source, evidenceHash)
                    SniperSync.validateRequest(baseline, pts, requested)
                    val request = if (requested.impacts.isEmpty()) {
                        stage("Checking sniper shots against gameplay audio and frames")
                        val retained = baseline.candidates.map { it.id }.toHashSet()
                        val excluded = evidence.candidates.filter { it.id !in retained && it.after > it.before }
                        val automatic = detectSniperImpacts(context, video, baseline, pts, excluded, ::checkpoint)
                        if (automatic.isNotEmpty()) verifySource()
                        requested.copy(impacts = automatic)
                    } else requested
                    if (sniper == null && request.impacts.isEmpty()) return@withContext direct(original)
                    val shotPlan = if (evidence.creativeSamples.isEmpty() || request.impacts.isEmpty()) baseline else
                        EditNet.fromScan(video.id, source, evidenceHash, evidence, baseline.revision,
                            scanReview, doc.autoConfig.mode, request.impacts, ::checkpoint)
                    val shotMontage = if (shotPlan == baseline) original else EditNet.assemble(doc, shotPlan)
                    val visual = shotMontage.copy(sniperVisualImpacts = request.impacts)
                    if (sniper == null && shotMontage.audioClips.isEmpty()) return@withContext direct(visual)
                    val decision = try {
                        stage("Aligning verified shots to music")
                        MontageAudio.prepareSniper(context, shotMontage, pts, request, ::checkpoint)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        checkpoint()
                        if (sniper != null) throw e
                        android.util.Log.w("GhostSniperSync", "Keeping verified shot effects without beat retiming", e)
                        return@withContext direct(visual)
                    }
                    if (sniper == null && decision.plan.alignments.none { it.cueTick != null }) {
                        return@withContext direct(visual)
                    }
                    val adjusted = SniperSync.apply(shotPlan, pts, decision.plan)
                    val result = EditNet.assemble(doc, adjusted).copy(sniperSync = decision.plan,
                        sniperMusicPeaks = decision.musicPeaks, sniperVisualImpacts = request.impacts)
                    EditNet.verifyTimeline(result, adjusted)
                    direct(result, decision.cues)
                } else {
                    val expected = doc.sniperSync?.let { SniperSync.apply(plan, presentationTicks(), it) } ?: plan
                    if (doc.sniperVisualImpacts.isNotEmpty()) {
                        require(doc.autoConfig.mode == AutoMontageMode.SNIPER)
                        require(doc.sniperSync == null || doc.sniperSync.impacts == doc.sniperVisualImpacts)
                        SniperSync.validateRequest(expected, presentationTicks(),
                            SniperRequest(source, evidenceHash, doc.sniperVisualImpacts))
                    }
                    EditNet.verifyTimeline(doc, expected)
                    doc
                }
            } finally {
                policy.mediaStage.unlock()
            }
        }
}
