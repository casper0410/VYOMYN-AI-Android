package com.vyomyn.ai.media.timeline

import com.vyomyn.ai.core.performance.CodecSupportVerdict
import com.vyomyn.ai.core.performance.DeviceMediaCapabilities
import com.vyomyn.ai.core.performance.HardwareCapabilityInspector
import com.vyomyn.ai.domain.model.LayerBlendMode
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.media.effects.VyomynLutFactory
import java.io.File

data class PreflightIssue(
    val clipId: String?,
    val operation: String,
    val detail: String,
    val remedy: String
)

data class PreflightReport(
    val isValid: Boolean,
    val blockingIssues: List<PreflightIssue>,
    val warnings: List<String>,
    val resolvedWidth: Int,
    val resolvedHeight: Int,
    val expectedDurationUs: Long,
    val expectAudioTrack: Boolean
)

/**
 * Single preflight validator enforcing Audit H1, X1, X3:
 * Accounts for every non-neutral clip operation, referenced asset, custom LUT/font/freeze file,
 * exact codec capability `(width, height, fps, bitrate)`, and renderability BEFORE starting export.
 * Never silently omits layers or publishes inaccurate outputs.
 */
object CompositionPreflightValidator {

    fun validate(
        doc: ProjectDocument,
        capabilities: DeviceMediaCapabilities = HardwareCapabilityInspector.inspect()
    ): PreflightReport {
        val issues = ArrayList<PreflightIssue>()
        val warnings = ArrayList<String>()

        val (outW, outH) = doc.exportSettings.aspectRatio.resolveDimensions(doc.exportSettings.resolution.shortEdge)
        val expectedDurationUs = doc.totalDurationUs

        if (doc.videoClips.isEmpty()) {
            issues.add(
                PreflightIssue(
                    clipId = null,
                    operation = "Timeline",
                    detail = "Project contains no video clips to export.",
                    remedy = "Add at least one video clip in Pro Studio or Auto Studio."
                )
            )
        }

        if (doc.hasMissingAssets) {
            val missingNames = doc.assets.filter { it.isMissing }.joinToString(", ") { it.displayName }
            issues.add(
                PreflightIssue(
                    clipId = null,
                    operation = "Media Assets",
                    detail = "Missing source media: $missingNames.",
                    remedy = "Relink missing source media in Pro Studio before exporting."
                )
            )
        }

        val assetsById = doc.assets.associateBy { it.id }

        // Check multi-track secondary video clips (trackIndex > 0) honestly
        val secondaryVideoClips = doc.videoClips.filter { it.trackIndex > 0 }
        if (secondaryVideoClips.isNotEmpty()) {
            secondaryVideoClips.forEach { clip ->
                issues.add(
                    PreflightIssue(
                        clipId = clip.id,
                        operation = "Secondary Video Track",
                        detail = "Multi-track video overlay clip on track ${clip.trackIndex} cannot be flattened without losing timing.",
                        remedy = "Move clip to primary video track or use Image/PiP overlay."
                    )
                )
            }
        }

        for (clip in doc.videoClips) {
            val asset = assetsById[clip.assetId]
            if (asset == null) {
                issues.add(
                    PreflightIssue(
                        clipId = clip.id,
                        operation = "Clip Asset",
                        detail = "Clip references an unknown media asset (${clip.assetId}).",
                        remedy = "Remove or relink the clip before exporting."
                    )
                )
                continue
            }

            if (clip.isFreezeFrame) {
                val path = clip.freezeFrameImagePath
                if (path.isNullOrBlank() || !File(path).exists()) {
                    issues.add(
                        PreflightIssue(
                            clipId = clip.id,
                            operation = "Freeze Frame",
                            detail = "Freeze frame image file is missing on disk.",
                            remedy = "Delete and re-capture the freeze frame in Pro Studio."
                        )
                    )
                }
            }

            // Validate custom .cube 3D LUT if applied (E23)
            val customLut = clip.colorGrade.customLutPath
            if (!customLut.isNullOrBlank()) {
                val lutRes = VyomynLutFactory.validateCubeFile(File(customLut))
                if (lutRes.isFailure) {
                    issues.add(
                        PreflightIssue(
                            clipId = clip.id,
                            operation = "Custom 3D LUT (.cube)",
                            detail = lutRes.exceptionOrNull()?.message ?: "Invalid .cube LUT file.",
                            remedy = "Re-import a valid 3D .cube LUT or switch to a built-in LUT preset."
                        )
                    )
                }
            }

            // Non-NORMAL blend modes require a lower compositing video layer (E27)
            if (clip.trackIndex == 0 && clip.blendMode != LayerBlendMode.NORMAL) {
                issues.add(
                    PreflightIssue(
                        clipId = clip.id,
                        operation = "Blend Mode (${clip.blendMode.label})",
                        detail = "Blend mode '${clip.blendMode.label}' on primary track clip has no underlying video track to blend against.",
                        remedy = "Set primary track clip blend mode to Normal, or apply blend modes on overlay layers."
                    )
                )
            }
        }

        // Validate text overlay custom fonts (E24)
        for (textItem in doc.textOverlays) {
            val fontPath = textItem.customFontPath
            if (!fontPath.isNullOrBlank() && !File(fontPath).exists()) {
                issues.add(
                    PreflightIssue(
                        clipId = textItem.id,
                        operation = "Custom Font",
                        detail = "Custom font file for '${textItem.text}' is missing on disk.",
                        remedy = "Re-import the .ttf/.otf font or select a built-in font."
                    )
                )
            }
        }

        // Validate image/PiP overlay assets (E25)
        for (imgItem in doc.imageOverlays) {
            val asset = assetsById[imgItem.assetId]
            val path = asset?.managedCopyPath
            if (asset == null || path.isNullOrBlank() || !File(path).exists()) {
                issues.add(
                    PreflightIssue(
                        clipId = imgItem.id,
                        operation = "Image/PiP Overlay",
                        detail = "Overlay image '${imgItem.label}' managed copy is missing.",
                        remedy = "Re-import or remove the missing overlay image."
                    )
                )
            }
        }

        // Exact codec capability check (Audit X3)
        val verdict = capabilities.evaluateExportConfiguration(doc.exportSettings)
        when (verdict) {
            CodecSupportVerdict.UNSUPPORTED -> {
                issues.add(
                    PreflightIssue(
                        clipId = null,
                        operation = "Codec Capability",
                        detail = "This device's encoders do not support ${outW}×${outH} @ ${doc.exportSettings.frameRate}fps (${doc.exportSettings.codec.label}).",
                        remedy = "Choose a supported resolution, frame rate, bitrate, or codec."
                    )
                )
            }
            CodecSupportVerdict.SOFTWARE_ONLY -> {
                warnings.add("Hardware encoder unavailable for ${outW}×${outH} @ ${doc.exportSettings.frameRate}fps; software encoding will be used.")
            }
            CodecSupportVerdict.HARDWARE_SUPPORTED, CodecSupportVerdict.UNKNOWN_RUNTIME -> Unit
        }

        val hasUnmutedVideoAudio = doc.videoClips.any { clip ->
            !clip.muted && !clip.isFreezeFrame && (assetsById[clip.assetId]?.hasAudio == true)
        }
        val hasUnmutedAudioTrack = doc.audioClips.any { !it.muted }

        return PreflightReport(
            isValid = issues.isEmpty(),
            blockingIssues = issues,
            warnings = warnings,
            resolvedWidth = outW,
            resolvedHeight = outH,
            expectedDurationUs = expectedDurationUs,
            expectAudioTrack = hasUnmutedVideoAudio || hasUnmutedAudioTrack
        )
    }
}
