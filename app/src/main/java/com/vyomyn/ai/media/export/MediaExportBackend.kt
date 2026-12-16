package com.vyomyn.ai.media.export

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.vyomyn.ai.core.performance.HardwareCapabilityInspector
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.media.audio.VyomynMultiTrackAudioMixer
import com.vyomyn.ai.media.effects.BoundedVideoReverser
import com.vyomyn.ai.media.timeline.CompositionPreflightValidator
import com.vyomyn.ai.media.timeline.Media3CompositionCompiler
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

sealed interface ExportBackendOutcome {
    data class Success(
        val outputFile: File,
        val validation: ExportValidationResult,
        val warnings: List<String>
    ) : ExportBackendOutcome

    data object Cancelled : ExportBackendOutcome

    data class Failure(
        val category: String,
        val message: String
    ) : ExportBackendOutcome
}

/**
 * Isolated media export backend interface with per-job [ExportCancellationToken] support (Audit D4).
 */
interface MediaExportBackend {
    suspend fun exportProject(
        doc: ProjectDocument,
        tempOutputFile: File,
        finalOutputFile: File,
        cancellationToken: ExportCancellationToken,
        onProgress: (Float, String) -> Unit
    ): ExportBackendOutcome

    fun cancelExport(jobId: String)
}

@OptIn(UnstableApi::class)
class Media3ExportBackend(
    private val context: Context
) : MediaExportBackend {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeTransformers = ConcurrentHashMap<String, Transformer>()

    override suspend fun exportProject(
        doc: ProjectDocument,
        tempOutputFile: File,
        finalOutputFile: File,
        cancellationToken: ExportCancellationToken,
        onProgress: (Float, String) -> Unit
    ): ExportBackendOutcome {
        if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled

        val workDir = File(tempOutputFile.parentFile, "work_${cancellationToken.jobId}").apply { mkdirs() }
        try {
            // 1. Run single preflight validator before doing any heavy work (Audit H1, X1, X3)
            onProgress(Float.NaN, "Validating timeline, assets & device codec support...")
            val caps = HardwareCapabilityInspector.inspect()
            val preflight = CompositionPreflightValidator.validate(doc, caps)
            if (!preflight.isValid) {
                val first = preflight.blockingIssues.first()
                return ExportBackendOutcome.Failure(
                    category = "PREFLIGHT_BLOCKED_${first.operation.uppercase().replace(' ', '_')}",
                    message = "${first.operation}: ${first.detail} ${first.remedy}"
                )
            }
            if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled

            val assetsById = doc.assets.associateBy { it.id }

            // 2. Bounded GOP reversal for any clip with isReversed = true (Audit E07)
            val reversedClips = doc.videoClips.filter { it.isReversed && !it.isFreezeFrame }
            val reversedFiles = HashMap<String, File>()
            if (reversedClips.isNotEmpty()) {
                onProgress(Float.NaN, "Reversing ${reversedClips.size} clip(s) via bounded GOP pass...")
                for ((idx, clip) in reversedClips.withIndex()) {
                    if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled
                    val asset = assetsById[clip.assetId]
                        ?: return ExportBackendOutcome.Failure("MISSING_ASSET", "Missing asset for reversed clip.")
                    val revFile = File(workDir, "rev_${clip.id}.mp4")
                    val revRes = BoundedVideoReverser.reverseClipToTempMp4(
                        context = context,
                        asset = asset,
                        clip = clip,
                        outputMp4File = revFile,
                        cancellationToken = cancellationToken
                    )
                    if (revRes.isFailure) {
                        if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled
                        return ExportBackendOutcome.Failure(
                            category = "REVERSE_PASS_FAILED",
                            message = "Unable to reverse '${asset.displayName}': ${revRes.exceptionOrNull()?.message}"
                        )
                    }
                    reversedFiles[clip.id] = revRes.getOrThrow()
                    onProgress((idx + 1).toFloat() / reversedClips.size, "Reversed clip ${idx + 1}/${reversedClips.size}")
                }
            }
            if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled

            // 3. Synchronized floating-point PCM multi-track audio mix (Audit E17, E18)
            var creative: androidx.media3.common.Effect? = null
            var mixedAudioWav: File? = null
            if (com.vyomyn.ai.media.audio.MontageAudio.active(doc) || doc.audioClips.any { !it.muted }) {
                onProgress(Float.NaN, "Mixing multi-track audio at exact timeline offsets...")
                val wavTarget = File(workDir, "mixed_audio.wav")
                val mixRes = VyomynMultiTrackAudioMixer.mixProjectAudioClipsToWav(
                    context = context,
                    doc = doc,
                    outputWavFile = wavTarget,
                    effect = { creative = it },
                    cancellationToken = cancellationToken
                )
                if (mixRes.isFailure) {
                    if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled
                    return ExportBackendOutcome.Failure(
                        category = "AUDIO_MIX_FAILED",
                        message = "Audio multi-track mix failed: ${mixRes.exceptionOrNull()?.message}"
                    )
                }
                mixedAudioWav = mixRes.getOrNull()
            }
            if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled

            // 4. Compile Media3 Composition with all GPU shaders, timed overlays & frame cadence
            onProgress(Float.NaN, "Compiling timeline composition...")
            val compiledResult = Media3CompositionCompiler.compileForExport(
                doc = doc,
                context = context,
                reversedClipFiles = reversedFiles,
                mixedAudioTrackFile = mixedAudioWav, creative = creative
            )
            if (compiledResult.isFailure) {
                return ExportBackendOutcome.Failure(
                    category = "COMPOSITION_ERROR",
                    message = compiledResult.exceptionOrNull()?.message ?: "Failed to compile timeline."
                )
            }
            val compiled = compiledResult.getOrThrow()

            if (tempOutputFile.exists()) tempOutputFile.delete()
            tempOutputFile.parentFile?.mkdirs()

            // 5. Run Media3 Transformer with per-job cancellation token
            val rawOutcome = runTransformerOnMainLooper(
                doc = doc,
                compiled = compiled,
                tempOutputFile = tempOutputFile,
                cancellationToken = cancellationToken,
                onProgress = onProgress
            )

            if (rawOutcome !is ExportBackendOutcome.Success) {
                runCatching { tempOutputFile.delete() }
                return rawOutcome
            }
            if (cancellationToken.isCancelled) {
                runCatching { tempOutputFile.delete() }
                return ExportBackendOutcome.Cancelled
            }

            // 6. Strict post-export stream & frame validation BEFORE promoting to final path (Audit X4)
            onProgress(Float.NaN, "Validating exported dimensions, duration, audio & frames...")
            val validation = ExportOutputValidator.validateFile(
                file = tempOutputFile,
                expectedWidth = compiled.outputWidth,
                expectedHeight = compiled.outputHeight,
                expectedDurationUs = compiled.expectedDurationUs,
                expectAudioTrack = compiled.expectAudioTrack,
                verifyDecodedFrames = true
            )
            if (!validation.isValid) {
                runCatching { tempOutputFile.delete() }
                return ExportBackendOutcome.Failure(
                    category = "OUTPUT_VALIDATION_FAILED",
                    message = validation.errorReason ?: "Exported output failed stream validation."
                )
            }
            if (cancellationToken.isCancelled) {
                runCatching { tempOutputFile.delete() }
                return ExportBackendOutcome.Cancelled
            }

            val audit = try {
                val pacing = OutputPacing.audit(tempOutputFile,doc,cancellationToken)
                if (com.vyomyn.ai.media.audio.MontageAudio.active(doc)) {
                    onProgress(Float.NaN, "Checking decoded stereo peaks")
                    listOf(pacing,VyomynMultiTrackAudioMixer.inspectAac(context,tempOutputFile,cancellationToken))
                } else listOf(pacing)
            } catch (e: Exception) {
                if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled
                return ExportBackendOutcome.Failure("OUTPUT_PACING_FAILED",e.message ?: "Output timing validation failed.")
            }
            if (cancellationToken.isCancelled) return ExportBackendOutcome.Cancelled
            // 7. Atomic promotion to final unique output path
            finalOutputFile.parentFile?.mkdirs()
            // Both locations are app-private on the same volume. Never expose a partial copy.
            val promoted = !finalOutputFile.exists() && tempOutputFile.renameTo(finalOutputFile)
            if (!promoted) {
                runCatching { tempOutputFile.delete() }
                return ExportBackendOutcome.Failure(
                    category = "FINALIZE_IO_ERROR",
                    message = "Unable to finalize validated export file."
                )
            }

            onProgress(1f, "Export validated and ready")
            return ExportBackendOutcome.Success(
                outputFile = finalOutputFile,
                validation = validation,
                warnings = preflight.warnings + compiled.warnings + audit
            )
        } finally {
            runCatching { tempOutputFile.delete() }
            runCatching { workDir.deleteRecursively() }
        }
    }

    override fun cancelExport(jobId: String) {
        mainHandler.post {
            activeTransformers.remove(jobId)?.let { transformer ->
                runCatching { transformer.cancel() }
            }
        }
    }

    private suspend fun runTransformerOnMainLooper(
        doc: ProjectDocument,
        compiled: Media3CompositionCompiler.CompilationResult,
        tempOutputFile: File,
        cancellationToken: ExportCancellationToken,
        onProgress: (Float, String) -> Unit
    ): ExportBackendOutcome {
        var unregister: (() -> Unit)? = null
        try {
            return awaitTransformer(doc, compiled, tempOutputFile, cancellationToken, onProgress) { unregister = it }
        } finally {
            unregister?.invoke()
            // A cancelled coroutine can resume before its cancellation message reaches the main looper.
            // Finish Media3 teardown here before the caller unlinks inputs or releases the media lease.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching { activeTransformers.remove(cancellationToken.jobId)?.cancel() }
            }
        }
    }

    private suspend fun awaitTransformer(
        doc: ProjectDocument,
        compiled: Media3CompositionCompiler.CompilationResult,
        tempOutputFile: File,
        cancellationToken: ExportCancellationToken,
        onProgress: (Float, String) -> Unit,
        onRegistered: (() -> Unit) -> Unit
    ): ExportBackendOutcome = suspendCancellableCoroutine { cont: CancellableContinuation<ExportBackendOutcome> ->
        val settled = AtomicBoolean(false)
        val progressHolder = ProgressHolder()
        val jobId = cancellationToken.jobId

        fun finishOnce(outcome: ExportBackendOutcome) {
            if (settled.compareAndSet(false, true)) {
                activeTransformers.remove(jobId)
                if (cont.isActive) cont.resume(outcome)
            }
        }

        fun stopOnMain() {
            mainHandler.post {
                runCatching { activeTransformers.remove(jobId)?.cancel() }
                finishOnce(ExportBackendOutcome.Cancelled)
            }
        }
        onRegistered(cancellationToken.addOnCancelListener { stopOnMain() })

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                if (cancellationToken.isCancelled) {
                    finishOnce(ExportBackendOutcome.Cancelled)
                } else {
                    finishOnce(
                        ExportBackendOutcome.Success(
                            outputFile = tempOutputFile,
                            validation = ExportValidationResult(isValid = true),
                            warnings = compiled.warnings
                        )
                    )
                }
            }

            override fun onError(
                composition: androidx.media3.transformer.Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                if (cancellationToken.isCancelled) {
                    finishOnce(ExportBackendOutcome.Cancelled)
                } else {
                    finishOnce(
                        ExportBackendOutcome.Failure(
                            category = "MEDIA3_TRANSFORMER_ERROR_${exportException.errorCode}",
                            message = exportException.message ?: "Hardware export failed (${exportException.errorCodeName})"
                        )
                    )
                }
            }
        }

        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(doc.exportSettings.effectiveVideoBitrateBps())
                    .build()
            )
            .setEnableFallback(false) // Never silently downgrade requested resolution/FPS/codec
            .build()

        val videoMime = doc.exportSettings.codec.mimeType

        mainHandler.post {
            if (cancellationToken.isCancelled || !cont.isActive) {
                finishOnce(ExportBackendOutcome.Cancelled)
                return@post
            }
            try {
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(videoMime)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(listener)
                    .build()

                activeTransformers[jobId] = transformer
                onProgress(Float.NaN, "Rendering video")
                transformer.start(compiled.composition, tempOutputFile.absolutePath)

                val pollRunnable = object : Runnable {
                    override fun run() {
                        if (settled.get()) return
                        if (cancellationToken.isCancelled) {
                            runCatching { transformer.cancel() }
                            finishOnce(ExportBackendOutcome.Cancelled)
                            return
                        }
                        val state = transformer.getProgress(progressHolder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val fraction = progressHolder.progress.coerceIn(0, 100) / 100f
                            onProgress(fraction, "Rendering video")
                        }
                        mainHandler.postDelayed(this, 250L)
                    }
                }
                mainHandler.postDelayed(pollRunnable, 250L)
            } catch (t: Throwable) {
                runCatching { activeTransformers.remove(jobId)?.cancel() }
                finishOnce(
                    ExportBackendOutcome.Failure(
                        category = "TRANSFORMER_INIT_ERROR",
                        message = t.message ?: "Unable to initialize Media3 hardware encoder"
                    )
                )
            }
        }

        cont.invokeOnCancellation { stopOnMain() }
    }
}
