package com.vyomyn.ai.media.timeline

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.TransitionType
import com.vyomyn.ai.ghost.sniper.SniperMotion
import com.vyomyn.ai.media.effects.VyomynColorMatrixEffect
import com.vyomyn.ai.media.effects.VyomynGainFadeAudioProcessor
import com.vyomyn.ai.media.effects.VyomynKeyframeAndMotionMatrixEffect
import com.vyomyn.ai.media.effects.VyomynLutFactory
import com.vyomyn.ai.media.effects.VyomynOverlayFactory
import com.vyomyn.ai.media.effects.VyomynSpeedProvider
import com.vyomyn.ai.media.effects.VyomynTransitionFadeEffect
import com.vyomyn.ai.media.effects.VyomynUnifiedVideoEffect
import java.io.File

/**
 * Isolated compiler translating a preflight-verified [ProjectDocument] into a Media3 [Composition].
 *
 * - Always compiles from original media references (never preview proxies) (P1).
 * - Uses pre-rendered reversed clip files from [reversedClipFiles] when `clip.isReversed == true` (E07).
 * - Attaches [VyomynUnifiedVideoEffect] for GPU Highlights/Shadows, HSL, Sharpness, Blur, Vignette,
 *   Chromatic Aberration, Glitch, Masks, and Keyframed Opacity (E21, E22, E26, E27).
 * - Uses a synchronized mixed multi-track PCM WAV track ([mixedAudioTrackFile]) when secondary
 *   audio clips exist so exact [timelineStartUs] offsets, silence gaps, and overlaps are preserved (E17, E18).
 * - Applies explicit target frame-rate cadence via [FrameDropEffect] (X2).
 */
@OptIn(UnstableApi::class)
object Media3CompositionCompiler {

    data class CompilationResult(
        val composition: Composition,
        val outputWidth: Int,
        val outputHeight: Int,
        val expectedDurationUs: Long,
        val expectAudioTrack: Boolean,
        val warnings: List<String>
    )

    fun compileForExport(
        doc: ProjectDocument,
        context: Context? = null,
        reversedClipFiles: Map<String, File> = emptyMap(),
        mixedAudioTrackFile: File? = null,
        creative: Effect? = null,
        montagePreview: Boolean = false
    ): Result<CompilationResult> {
        return runCatching {
            require(doc.videoClips.isNotEmpty()) { "Project contains no video clips to export." }
            require(!doc.hasMissingAssets) { "One or more source media files are missing. Relink missing media before exporting." }

            val warnings = ArrayList<String>()
            val assetsById = doc.assets.associateBy { it.id }
            val (outW, outH) = doc.exportSettings.aspectRatio.resolveDimensions(doc.exportSettings.resolution.shortEdge)
            val targetFps = doc.exportSettings.frameRate.coerceIn(24, 60)

            val primaryClips = doc.videoClips
                .filter { it.trackIndex == 0 }
                .sortedBy { it.timelineStartUs }

            val sniperRamps = SniperMotion.ramps(doc)
            val editedVideoItems = primaryClips.map { clip ->
                val asset = assetsById[clip.assetId]
                    ?: throw IllegalStateException("Missing media reference for clip ${clip.id}")

                val reversedFile = if (clip.isReversed && !clip.isFreezeFrame) reversedClipFiles[clip.id] else null
                if (clip.isReversed && !clip.isFreezeFrame && reversedFile == null) {
                    throw IllegalStateException("Reversed clip '${asset.displayName}' was not pre-reversed before compilation.")
                }

                val mediaUri = when {
                    clip.isFreezeFrame && !clip.freezeFrameImagePath.isNullOrBlank() ->
                        Uri.fromFile(File(clip.freezeFrameImagePath))
                    reversedFile != null ->
                        Uri.fromFile(reversedFile)
                    !asset.managedCopyPath.isNullOrBlank() ->
                        Uri.fromFile(File(asset.managedCopyPath))
                    else ->
                        Uri.parse(asset.uriString)
                }

                val mediaItemBuilder = MediaItem.Builder().setUri(mediaUri)
                // Reversed temp MP4 is already trimmed to [sourceStartUs, sourceEndUs]
                if (!clip.isFreezeFrame && reversedFile == null) {
                    mediaItemBuilder.setClippingConfiguration(clip.mediaRange())
                }

                val videoEffects = ArrayList<Effect>()
                val audioProcessors = ArrayList<AudioProcessor>()

                // 1. Crop (Media3 NDC)
                if (!clip.crop.isDefault) {
                    val ndcLeft = clip.crop.left * 2f - 1f
                    val ndcRight = clip.crop.right * 2f - 1f
                    val ndcTop = 1f - clip.crop.top * 2f
                    val ndcBottom = 1f - clip.crop.bottom * 2f
                    if (ndcRight > ndcLeft + 0.05f && ndcTop > ndcBottom + 0.05f) {
                        videoEffects.add(Crop(ndcLeft, ndcRight, ndcBottom, ndcTop))
                    }
                }

                // 2. Rotate & Flip
                if (clip.rotationDegrees != 0 || clip.flipHorizontal || clip.flipVertical) {
                    videoEffects.add(
                        ScaleAndRotateTransformation.Builder()
                            .setRotationDegrees(clip.rotationDegrees.toFloat())
                            .setScale(
                                if (clip.flipHorizontal) -1f else 1f,
                                if (clip.flipVertical) -1f else 1f
                            )
                            .build()
                    )
                }

                // 3. Keyframes, Position/Scale/Rotation, Zoom/Slide/Wipe transitions, Shake/Zoom Pulse
                videoEffects.add(VyomynKeyframeAndMotionMatrixEffect(clip))

                // 4. Fade / Dissolve transition boundaries
                val fadeInUs = if (clip.transitionIn.type == TransitionType.FADE || clip.transitionIn.type == TransitionType.DISSOLVE) {
                    clip.transitionIn.durationUs
                } else 0L
                val fadeOutUs = if (clip.transitionOut.type == TransitionType.FADE || clip.transitionOut.type == TransitionType.DISSOLVE) {
                    clip.transitionOut.durationUs
                } else 0L
                if (fadeInUs > 0L || fadeOutUs > 0L) {
                    videoEffects.add(VyomynTransitionFadeEffect(clip.timelineDurationUs, fadeInUs, fadeOutUs))
                }

                // 5. Linear 4x4 RGBA color matrix + 3D LUT with intensity
                if (!clip.colorGrade.isNeutral) {
                    videoEffects.add(VyomynColorMatrixEffect(clip.colorGrade))
                    VyomynLutFactory.createSingleColorLut(
                        presetId = clip.colorGrade.lutPresetId,
                        customCubeFilePath = clip.colorGrade.customLutPath,
                        intensity = clip.colorGrade.lutIntensity
                    )?.let { lutEffect ->
                        videoEffects.add(lutEffect)
                    }
                }

                // 6. Unified GPU Shader: Highlights/Shadows, HSL, Sharpness, Blur, Vignette, Chromatic, Glitch, SDF Masks, Opacity
                if (VyomynUnifiedVideoEffect.needsShaderPass(clip)) {
                    videoEffects.add(VyomynUnifiedVideoEffect(clip))
                }

                // 7. Constant Speed or Piecewise Speed Ramp via canonical TimelineTimeMap
                val hasSpeedRamp = clip.speedRampPoints.size >= 2
                val sniperRamp = sniperRamps[clip.id]
                if (sniperRamp != null) {
                    val provider = object : SpeedProvider {
                        override fun getSpeed(timeUs: Long) = sniperRamp.rateAt(timeUs).also { rate ->
                            if (rate != 1f) com.vyomyn.ai.feature.diagnostics.BenchmarkTrace.hit("Render.sniperSpeedProvider", rate.toString())
                        }
                        override fun getNextSpeedChangeTimeUs(timeUs: Long) =
                            sniperRamp.nextChangeAfter(timeUs) ?: C.TIME_UNSET
                    }
                    // Preview maps samples before scheduling; export maps decoded frame
                    // timestamps independently of the removed source audio track.
                    videoEffects.add(if (montagePreview) Effects.createExperimentalSpeedChangingEffect(provider).second
                        else SpeedChangeEffect(provider))
                } else if (!clip.isFreezeFrame && (hasSpeedRamp || kotlin.math.abs(clip.speed - 1f) > 0.01f)) {
                    val speedProvider = VyomynSpeedProvider(
                        clipSourceDurationUs = clip.sourceDurationUs,
                        constantSpeed = clip.speed,
                        rampPoints = clip.speedRampPoints
                    )
                    val speedPair = Effects.createExperimentalSpeedChangingEffect(speedProvider)
                    audioProcessors.add(speedPair.first)
                    videoEffects.add(speedPair.second)
                }

                // 8. Embedded clip audio gain / mute / fade envelopes
                if (!clip.isFreezeFrame && reversedFile == null && !clip.muted &&
                    (kotlin.math.abs(clip.volume - 1f) > 0.01f || clip.fadeInUs > 0L || clip.fadeOutUs > 0L)
                ) {
                    audioProcessors.add(
                        VyomynGainFadeAudioProcessor(
                            volume = clip.volume,
                            muted = clip.muted,
                            totalDurationUs = clip.timelineDurationUs,
                            fadeInUs = clip.fadeInUs,
                            fadeOutUs = clip.fadeOutUs
                        )
                    )
                }

                val itemBuilder = EditedMediaItem.Builder(mediaItemBuilder.build())
                    .setRemoveAudio((mixedAudioTrackFile != null &&
                        com.vyomyn.ai.media.audio.MontageAudio.active(doc)) || clip.muted || clip.isFreezeFrame || reversedFile != null)
                    .setEffects(Effects(audioProcessors, videoEffects))

                if (montagePreview) itemBuilder.setDurationUs(maxOf(asset.durationUs, clip.sourceEndUs))
                if (clip.isFreezeFrame) {
                    itemBuilder.setDurationUs(clip.timelineDurationUs)
                    itemBuilder.setFrameRate(targetFps)
                }
                itemBuilder.build()
            }

            val sequences = ArrayList<EditedMediaItemSequence>()
            sequences.add(EditedMediaItemSequence.Builder(editedVideoItems).build())

            // Synchronized multi-track PCM mixed audio sequence (Audit E17, E18)
            if (mixedAudioTrackFile != null && mixedAudioTrackFile.exists() && mixedAudioTrackFile.length() > 44L) {
                val mixedItem = MediaItem.Builder()
                    .setUri(Uri.fromFile(mixedAudioTrackFile))
                    .build()
                val editedAudio = EditedMediaItem.Builder(mixedItem)
                    .setRemoveVideo(true)
                    .apply { if (montagePreview) setDurationUs(doc.totalDurationUs) }
                    .build()
                sequences.add(
                    EditedMediaItemSequence.Builder(listOf(editedAudio))
                        .setIsLooping(false)
                        .build()
                )
            } else {
                // Direct fallback when caller didn't pre-mix (e.g. unit test compiling directly)
                val activeAudioClips = doc.audioClips.filterNot { it.muted }.sortedBy { it.timelineStartUs }
                if (activeAudioClips.isNotEmpty()) {
                    val editedAudioItems = activeAudioClips.mapNotNull { aClip ->
                        val asset = assetsById[aClip.assetId] ?: return@mapNotNull null
                        val uri = if (!asset.managedCopyPath.isNullOrBlank()) {
                            Uri.fromFile(File(asset.managedCopyPath))
                        } else {
                            Uri.parse(asset.uriString)
                        }
                        val item = MediaItem.Builder()
                            .setUri(uri)
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder()
                                    .setStartPositionUs(aClip.sourceStartUs)
                                    .setEndPositionUs(aClip.sourceEndUs)
                                    .build()
                            )
                            .build()
                        val processor = VyomynGainFadeAudioProcessor(
                            volume = aClip.volume,
                            muted = aClip.muted,
                            totalDurationUs = aClip.timelineDurationUs,
                            fadeInUs = aClip.fadeInUs,
                            fadeOutUs = aClip.fadeOutUs
                        )
                        EditedMediaItem.Builder(item)
                            .setRemoveVideo(true)
                            .setEffects(Effects(listOf(processor), emptyList()))
                            .build()
                    }
                    if (editedAudioItems.isNotEmpty()) {
                        sequences.add(
                            EditedMediaItemSequence.Builder(editedAudioItems)
                                .setIsLooping(false)
                                .build()
                        )
                    }
                }
            }

            // Global Composition-level Presentation (exact aspect ratio & resolution), Frame-rate cadence, & Timed Overlays
            val globalVideoEffects = ArrayList<Effect>()
            creative?.let { globalVideoEffects.add(it) }
            if (!montagePreview) {
                globalVideoEffects.add(
                    Presentation.createForWidthAndHeight(
                        outW,
                        outH,
                        when (doc.exportSettings.aspectRatio) {
                            com.vyomyn.ai.domain.model.AspectRatio.RATIO_9_16,
                            com.vyomyn.ai.domain.model.AspectRatio.RATIO_1_1 -> Presentation.LAYOUT_SCALE_TO_FIT
                            else -> Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        }
                    )
                )
                globalVideoEffects.add(
                    FrameDropEffect.createDefaultFrameDropEffect(targetFps.toFloat())
                )
            }
            VyomynOverlayFactory.buildOverlayEffect(
                context = context,
                textOverlays = doc.textOverlays,
                imageOverlays = doc.imageOverlays,
                assetsById = assetsById
            )?.let { overlayEffect ->
                globalVideoEffects.add(overlayEffect)
            }

            val composition = Composition.Builder(sequences)
                .setEffects(Effects(emptyList(), globalVideoEffects))
                .build()

            val hasVideoAudio = primaryClips.any { !it.muted && !it.isFreezeFrame && (assetsById[it.assetId]?.hasAudio == true) }
            val hasMixedAudio = mixedAudioTrackFile != null || doc.audioClips.any { !it.muted }

            CompilationResult(
                composition = composition,
                outputWidth = outW,
                outputHeight = outH,
                expectedDurationUs = doc.totalDurationUs,
                expectAudioTrack = hasVideoAudio || hasMixedAudio,
                warnings = warnings
            )
        }
    }
}
