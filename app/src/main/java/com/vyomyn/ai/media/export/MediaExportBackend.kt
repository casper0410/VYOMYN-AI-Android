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
import com.vyomyn.ai.media.timeline.Media3CompositionCompiler
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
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
 * Isolated media export backend interface so experimental or platform-limited rendering backends
 * can be swapped without modifying domain or UI layers.
 */
interface MediaExportBackend {
    suspend fun exportProject(
        doc: ProjectDocument,
        tempOutputFile: File,
        finalOutputFile: File,
        onProgress: (Float, String) -> Unit
    ): ExportBackendOutcome

    fun cancelActiveExport()
}

@OptIn(UnstableApi::class)
class Media3ExportBackend(
    private val context: Context
) : MediaExportBackend {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var activeTransformer: Transformer? = null
    private val cancelRequested = AtomicBoolean(false)

    override suspend fun exportProject(
        doc: ProjectDocument,
        tempOutputFile: File,
        finalOutputFile: File,
        onProgress: (Float, String) -> Unit
    ): ExportBackendOutcome {
        cancelRequested.set(false)

        // Verify hardware codec combination honestly — NEVER silently downgrade requested resolution/FPS
        val caps = HardwareCapabilityInspector.inspect()
        val settings = doc.exportSettings
        if (!caps.isExportCombinationSupported(settings.codec, settings.resolution, settings.frameRate, settings.aspectRatio)) {
            return ExportBackendOutcome.Failure(
                category = "UNSUPPORTED_CODEC_COMBINATION",
                message = "This device's MediaCodec encoder does not support ${settings.resolution.label} @ ${settings.frameRate}fps (${settings.codec.label}). Select a supported export configuration."
            )
        }

        onProgress(0.02f, "Compiling timeline composition...")
        val compiledResult = Media3CompositionCompiler.compileForExport(doc)
        if (compiledResult.isFailure) {
            return ExportBackendOutcome.Failure(
                category = "COMPOSITION_ERROR",
                message = compiledResult.exceptionOrNull()?.message ?: "Failed to compile timeline."
            )
        }
        val compiled = compiledResult.getOrThrow()

        if (tempOutputFile.exists()) tempOutputFile.delete()
        tempOutputFile.parentFile?.mkdirs()

        val rawOutcome = runTransformerOnMainLooper(
            doc = doc,
            compiled = compiled,
            tempOutputFile = tempOutputFile,
            onProgress = onProgress
        )

        if (rawOutcome !is ExportBackendOutcome.Success) {
            runCatching { tempOutputFile.delete() }
            return rawOutcome
        }

        // Validate temporary file BEFORE promoting to final path
        onProgress(0.96f, "Validating exported video & audio streams...")
        val validation = ExportOutputValidator.validateFile(tempOutputFile)
        if (!validation.isValid) {
            runCatching { tempOutputFile.delete() }
            return ExportBackendOutcome.Failure(
                category = "OUTPUT_VALIDATION_FAILED",
                message = validation.errorReason ?: "Exported output failed stream validation."
            )
        }

        finalOutputFile.parentFile?.mkdirs()
        if (finalOutputFile.exists()) finalOutputFile.delete()
        val promoted = tempOutputFile.renameTo(finalOutputFile) || runCatching {
            tempOutputFile.copyTo(finalOutputFile, overwrite = true)
            tempOutputFile.delete()
            true
        }.getOrDefault(false)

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
            warnings = compiled.warnings
        )
    }

    override fun cancelActiveExport() {
        cancelRequested.set(true)
        mainHandler.post {
            runCatching { activeTransformer?.cancel() }
            activeTransformer = null
        }
    }

    private suspend fun runTransformerOnMainLooper(
        doc: ProjectDocument,
        compiled: Media3CompositionCompiler.CompilationResult,
        tempOutputFile: File,
        onProgress: (Float, String) -> Unit
    ): ExportBackendOutcome = suspendCancellableCoroutine { cont: CancellableContinuation<ExportBackendOutcome> ->
        val settled = AtomicBoolean(false)
        val progressHolder = ProgressHolder()

        fun finishOnce(outcome: ExportBackendOutcome) {
            if (settled.compareAndSet(false, true)) {
                activeTransformer = null
                if (cont.isActive) cont.resume(outcome)
            }
        }

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                finishOnce(
                    ExportBackendOutcome.Success(
                        outputFile = tempOutputFile,
                        validation = ExportValidationResult(isValid = true),
                        warnings = compiled.warnings
                    )
                )
            }

            override fun onError(
                composition: androidx.media3.transformer.Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                if (cancelRequested.get()) {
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
            .setEnableFallback(false) // Do not silently downgrade user's requested export quality
            .build()

        val videoMime = doc.exportSettings.codec.mimeType

        mainHandler.post {
            if (cancelRequested.get() || !cont.isActive) {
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

                activeTransformer = transformer
                transformer.start(compiled.composition, tempOutputFile.absolutePath)

                val pollRunnable = object : Runnable {
                    override fun run() {
                        if (settled.get()) return
                        if (cancelRequested.get()) {
                            runCatching { transformer.cancel() }
                            finishOnce(ExportBackendOutcome.Cancelled)
                            return
                        }
                        val state = transformer.getProgress(progressHolder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val fraction = (progressHolder.progress.coerceIn(0, 100) / 100f) * 0.92f + 0.03f
                            onProgress(fraction, "Rendering hardware video (${progressHolder.progress}%)")
                        }
                        mainHandler.postDelayed(this, 250L)
                    }
                }
                mainHandler.postDelayed(pollRunnable, 250L)
            } catch (t: Throwable) {
                finishOnce(
                    ExportBackendOutcome.Failure(
                        category = "TRANSFORMER_INIT_ERROR",
                        message = t.message ?: "Unable to initialize Media3 hardware encoder"
                    )
                )
            }
        }

        cont.invokeOnCancellation {
            cancelActiveExport()
            finishOnce(ExportBackendOutcome.Cancelled)
        }
    }
}
