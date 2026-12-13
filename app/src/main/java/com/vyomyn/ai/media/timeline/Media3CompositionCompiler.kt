package com.vyomyn.ai.media.timeline

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.TransitionType
import com.vyomyn.ai.media.effects.VyomynColorMatrixEffect
import com.vyomyn.ai.media.effects.VyomynGainFadeAudioProcessor
import com.vyomyn.ai.media.effects.VyomynKeyframeAndMotionMatrixEffect
import com.vyomyn.ai.media.effects.VyomynLutFactory
import com.vyomyn.ai.media.effects.VyomynOverlayFactory
import com.vyomyn.ai.media.effects.VyomynSpeedProvider
import com.vyomyn.ai.media.effects.VyomynTransitionFadeEffect
import java.io.File

/**
 * Isolated compiler translating a non-destructive [ProjectDocument] into a Media3 [Composition].
 * Never modifies original source files; always compiles from original media references for export.
 */
@OptIn(UnstableApi::class)
object Media3CompositionCompiler {

    data class CompilationResult(
        val composition: Composition,
        val outputWidth: Int,
        val outputHeight: Int,
        val warnings: List<String>
    )

    fun compileForExport(doc: ProjectDocument): Result<CompilationResult> {
        return runCatching {
            require(doc.videoClips.isNotEmpty()) { "Project contains no video clips to export." }
            require(!doc.hasMissingAssets) { "One or more source media files are missing. Relink missing media before exporting." }

            val warnings = ArrayList<String>()
            val assetsById = doc.assets.associateBy { it.id }
            val (outW, outH) = doc.exportSettings.aspectRatio.resolveDimensions(doc.exportSettings.resolution.shortEdge)

            val primaryClips = doc.videoClips
                .filter { it.trackIndex == 0 }
                .sortedBy { it.timelineStartUs }

            val editedVideoItems = primaryClips.map { clip ->
                val asset = assetsById[clip.assetId]
                    ?: throw IllegalStateException("Missing media reference for clip ${clip.id}")

                if (clip.isReversed) {
                    warnings.add("Clip '${asset.displayName}' has Reverse enabled; Media3 Transformer exports forward-decoded GOPs (full hardware video reversal requires a native GOP-reversing backend).")
                }

                val mediaUri = if (clip.isFreezeFrame && !clip.freezeFrameImagePath.isNullOrBlank()) {
                    Uri.fromFile(File(clip.freezeFrameImagePath))
                } else if (!asset.managedCopyPath.isNullOrBlank()) {
                    Uri.fromFile(File(asset.managedCopyPath))
                } else {
                    Uri.parse(asset.uriString)
                }

                val mediaItemBuilder = MediaItem.Builder().setUri(mediaUri)
                if (!clip.isFreezeFrame) {
                    mediaItemBuilder.setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(clip.sourceStartUs)
                            .setEndPositionUs(clip.sourceEndUs)
                            .build()
                    )
                }

                val videoEffects = ArrayList<Effect>()
                val audioProcessors = ArrayList<AudioProcessor>()

                // Crop (Media3 normalized device coordinates: left [-1,1], right [-1,1], bottom [-1,1], top [-1,1])
                if (!clip.crop.isDefault) {
                    val ndcLeft = clip.crop.left * 2f - 1f
                    val ndcRight = clip.crop.right * 2f - 1f
                    val ndcTop = 1f - clip.crop.top * 2f
                    val ndcBottom = 1f - clip.crop.bottom * 2f
                    if (ndcRight > ndcLeft + 0.05f && ndcTop > ndcBottom + 0.05f) {
                        videoEffects.add(Crop(ndcLeft, ndcRight, ndcBottom, ndcTop))
                    }
                }

                // Rotate & Flip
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

                // Keyframes, Position/Scale/Rotation, Zoom/Slide/Wipe transitions, and Shake/Pulse Motion FX
                videoEffects.add(VyomynKeyframeAndMotionMatrixEffect(clip))

                // Fade / Dissolve transition boundaries
                val fadeInUs = if (clip.transitionIn.type == TransitionType.FADE || clip.transitionIn.type == TransitionType.DISSOLVE) {
                    clip.transitionIn.durationUs
                } else 0L
                val fadeOutUs = if (clip.transitionOut.type == TransitionType.FADE || clip.transitionOut.type == TransitionType.DISSOLVE) {
                    clip.transitionOut.durationUs
                } else 0L
                if (fadeInUs > 0L || fadeOutUs > 0L) {
                    videoEffects.add(VyomynTransitionFadeEffect(clip.timelineDurationUs, fadeInUs, fadeOutUs))
                }

                // Colour grading GPU matrix
                if (!clip.colorGrade.isNeutral) {
                    videoEffects.add(VyomynColorMatrixEffect(clip.colorGrade))
                    VyomynLutFactory.createSingleColorLut(
                        presetId = clip.colorGrade.lutPresetId,
                        customCubeFilePath = clip.colorGrade.customLutPath
                    )?.let { lutEffect ->
                        videoEffects.add(lutEffect)
                    }
                }

                // Constant Speed or Variable Speed Ramp via Media3 SpeedProvider
                val hasSpeedRamp = clip.speedRampPoints.size >= 2
                if (!clip.isFreezeFrame && (hasSpeedRamp || kotlin.math.abs(clip.speed - 1f) > 0.01f)) {
                    val speedProvider = VyomynSpeedProvider(
                        clipDurationUs = clip.sourceDurationUs,
                        constantSpeed = clip.speed,
                        rampPoints = clip.speedRampPoints
                    )
                    val speedPair = Effects.createExperimentalSpeedChangingEffect(speedProvider)
                    audioProcessors.add(speedPair.first)
                    videoEffects.add(speedPair.second)
                }

                // Audio gain / mute / fade envelopes
                if (!clip.isFreezeFrame && (!clip.muted && (kotlin.math.abs(clip.volume - 1f) > 0.01f || clip.fadeInUs > 0L || clip.fadeOutUs > 0L))) {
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
                    .setRemoveAudio(clip.muted || clip.isFreezeFrame)
                    .setEffects(Effects(audioProcessors, videoEffects))

                if (clip.isFreezeFrame) {
                    itemBuilder.setDurationUs(clip.timelineDurationUs)
                    itemBuilder.setFrameRate(doc.exportSettings.frameRate.coerceIn(24, 60))
                }
                itemBuilder.build()
            }

            val sequences = ArrayList<EditedMediaItemSequence>()
            sequences.add(EditedMediaItemSequence.Builder(editedVideoItems).build())

            // Secondary Audio Tracks (Local music, extracted audio, voice-over)
            val activeAudioClips = doc.audioClips
                .filterNot { it.muted }
                .sortedBy { it.timelineStartUs }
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

            // Global Composition-level Presentation (exact requested aspect ratio & resolution) + Overlays
            val globalVideoEffects = ArrayList<Effect>()
            globalVideoEffects.add(
                Presentation.createForWidthAndHeight(
                    outW,
                    outH,
                    Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                )
            )
            VyomynOverlayFactory.buildOverlayEffect(
                textOverlays = doc.textOverlays,
                imageOverlays = doc.imageOverlays,
                assetsById = assetsById
            )?.let { overlayEffect ->
                globalVideoEffects.add(overlayEffect)
            }

            val composition = Composition.Builder(sequences)
                .setEffects(Effects(emptyList(), globalVideoEffects))
                .build()

            CompilationResult(
                composition = composition,
                outputWidth = outW,
                outputHeight = outH,
                warnings = warnings
            )
        }
    }
}
