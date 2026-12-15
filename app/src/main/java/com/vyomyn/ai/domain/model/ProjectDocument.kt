package com.vyomyn.ai.domain.model

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.util.UUID

const val CURRENT_PROJECT_SCHEMA_VERSION = 1

@Serializable
enum class ProjectType {
    MONTAGE,
    EDIT
}

@Serializable
enum class ProjectStatus {
    DRAFT,
    EXPORTED,
    INTERRUPTED
}

@Serializable
enum class AspectRatio(
    val label: String,
    val subtitle: String,
    val ratioWidth: Int,
    val ratioHeight: Int
) {
    RATIO_16_9("16:9", "YouTube", 16, 9),
    RATIO_9_16("9:16", "Shorts", 9, 16),
    RATIO_1_1("1:1", "Social", 1, 1),
    RATIO_4_5("4:5", "Feed", 4, 5),
    RATIO_21_9("21:9", "Cinema", 21, 9);

    val floatRatio: Float get() = ratioWidth.toFloat() / ratioHeight.toFloat()

    fun resolveDimensions(shortEdgeOrHeight: Int): Pair<Int, Int> {
        val base = shortEdgeOrHeight.coerceAtLeast(360)
        val rawW: Int
        val rawH: Int
        if (ratioWidth >= ratioHeight) {
            rawH = base
            rawW = ((base.toLong() * ratioWidth) / ratioHeight).toInt()
        } else {
            rawW = base
            rawH = ((base.toLong() * ratioHeight) / ratioWidth).toInt()
        }
        // Align only to even pixels (YUV420 requirement) so exact visible dimensions
        // like 1920x1080, 1080x1920, 1080x1080, 1080x1350, and 2520x1080 are never distorted.
        val evenW = if (rawW % 2 == 0) rawW else rawW + 1
        val evenH = if (rawH % 2 == 0) rawH else rawH + 1
        return evenW to evenH
    }
}

@Serializable
enum class MediaAssetKind {
    VIDEO,
    AUDIO,
    IMAGE
}

@Serializable
data class MediaAssetRef(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val managedCopyPath: String? = null,
    val displayName: String,
    val kind: MediaAssetKind,
    val mimeType: String = "video/mp4",
    val durationUs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 30f,
    val rotationDegrees: Int = 0,
    val sizeBytes: Long = 0L,
    val hasAudio: Boolean = true,
    val isMissing: Boolean = false
) {
    fun effectivePathOrUri(): String = managedCopyPath ?: uriString
}

@Serializable
data class NormalizedCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f
) {
    val isDefault: Boolean get() = left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f
}

@Serializable
data class SpeedRampPoint(
    val normalizedPosition: Float, // 0f..1f across clip
    val speed: Float // 0.25f..4.0f
)

@Serializable
enum class TransitionType(val label: String) {
    NONE("None"),
    FADE("Fade"),
    DISSOLVE("Dissolve"),
    ZOOM("Zoom"),
    SLIDE("Slide"),
    WIPE("Wipe")
}

@Serializable
data class ClipTransition(
    val type: TransitionType = TransitionType.NONE,
    val durationUs: Long = 1_000_000L
)

@Serializable
enum class MotionEffectType(val label: String) {
    NONE("None"),
    BLUR("Blur"),
    SHAKE("Shake"),
    ZOOM_PULSE("Zoom Pulse"),
    VIGNETTE("Vignette"),
    CHROMATIC("Chromatic"),
    GLITCH("Glitch")
}

@Serializable
data class MotionEffectConfig(
    val type: MotionEffectType = MotionEffectType.NONE,
    val intensity: Float = 0.5f, // 0f..1f
    val durationUs: Long = 1_000_000L
)

@Serializable
data class ColorGradeSettings(
    val brightness: Float = 0f,     // -1f..1f
    val exposure: Float = 0f,       // -1f..1f
    val contrast: Float = 0f,       // -1f..1f
    val saturation: Float = 0f,     // -1f..1f
    val temperature: Float = 0f,    // -1f..1f
    val tint: Float = 0f,           // -1f..1f
    val highlights: Float = 0f,     // -1f..1f
    val shadows: Float = 0f,        // -1f..1f
    val sharpness: Float = 0f,      // 0f..1f
    val hslHueShift: Float = 0f,    // -180f..180f
    val hslSaturation: Float = 0f,  // -1f..1f
    val hslLightness: Float = 0f,   // -1f..1f
    val lutPresetId: String? = null,
    val customLutPath: String? = null,
    val lutIntensity: Float = 1f
) {
    val isNeutral: Boolean
        get() = brightness == 0f && exposure == 0f && contrast == 0f &&
            saturation == 0f && temperature == 0f && tint == 0f &&
            highlights == 0f && shadows == 0f && sharpness == 0f &&
            hslHueShift == 0f && hslSaturation == 0f && hslLightness == 0f &&
            lutPresetId == null && customLutPath == null
}

@Serializable
enum class MaskShape(val label: String) {
    NONE("None"),
    RECTANGLE("Rectangle"),
    CIRCLE("Circle"),
    LINEAR_SPLIT("Split")
}

@Serializable
data class MaskConfig(
    val shape: MaskShape = MaskShape.NONE,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val width: Float = 0.6f,
    val height: Float = 0.6f,
    val feather: Float = 0.05f,
    val inverted: Boolean = false
)

@Serializable
enum class LayerBlendMode(val label: String) {
    NORMAL("Normal"),
    SCREEN("Screen"),
    MULTIPLY("Multiply"),
    OVERLAY("Overlay"),
    ADD("Add")
}

@Serializable
data class LayerTransform(
    val positionX: Float = 0f, // -1f..1f normalized offset
    val positionY: Float = 0f, // -1f..1f normalized offset
    val scale: Float = 1f,     // 0.1f..4.0f
    val rotationDegrees: Float = 0f,
    val opacity: Float = 1f    // 0f..1f
)

@Serializable
data class TransformKeyframe(
    val id: String = UUID.randomUUID().toString(),
    val timeOffsetUs: Long, // relative to clip start
    val transform: LayerTransform
)

@Serializable
data class VideoClip(
    val id: String = UUID.randomUUID().toString(),
    val assetId: String,
    val trackIndex: Int = 0,
    val timelineStartUs: Long = 0L,
    val sourceStartUs: Long = 0L,
    val sourceEndUs: Long = 5_000_000L,
    val speed: Float = 1f,
    val speedRampPoints: List<SpeedRampPoint> = emptyList(),
    val isReversed: Boolean = false,
    val isFreezeFrame: Boolean = false,
    val freezeFrameImagePath: String? = null,
    val rotationDegrees: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val crop: NormalizedCrop = NormalizedCrop(),
    val colorGrade: ColorGradeSettings = ColorGradeSettings(),
    val transitionIn: ClipTransition = ClipTransition(),
    val transitionOut: ClipTransition = ClipTransition(),
    val motionEffect: MotionEffectConfig = MotionEffectConfig(),
    val mask: MaskConfig = MaskConfig(),
    val blendMode: LayerBlendMode = LayerBlendMode.NORMAL,
    val transform: LayerTransform = LayerTransform(),
    val keyframes: List<TransformKeyframe> = emptyList(),
    val volume: Float = 1f,
    val muted: Boolean = false,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L
) {
    val sourceDurationUs: Long get() = (sourceEndUs - sourceStartUs).coerceAtLeast(100_000L)

    val effectiveSpeed: Float
        get() = if (speedRampPoints.size >= 2) {
            speedRampPoints.map { it.speed }.average().toFloat().coerceIn(0.25f, 4.0f)
        } else {
            speed.coerceIn(0.25f, 4.0f)
        }

    val timelineDurationUs: Long
        get() = com.vyomyn.ai.domain.editing.TimelineTimeMap.computeTimelineDurationUs(
            sourceDurationUs = sourceDurationUs,
            constantSpeed = speed,
            rampPoints = speedRampPoints,
            isFreezeFrame = isFreezeFrame
        )

    val timelineEndUs: Long get() = timelineStartUs + timelineDurationUs
}

@Serializable
enum class AudioSourceType {
    MUSIC,
    EXTRACTED,
    VOICEOVER
}

@Serializable
data class AudioClip(
    val id: String = UUID.randomUUID().toString(),
    val assetId: String,
    val label: String,
    val sourceType: AudioSourceType = AudioSourceType.MUSIC,
    val trackIndex: Int = 0,
    val timelineStartUs: Long = 0L,
    val sourceStartUs: Long = 0L,
    val sourceEndUs: Long = 10_000_000L,
    val volume: Float = 0.85f,
    val muted: Boolean = false,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L
) {
    val timelineDurationUs: Long get() = (sourceEndUs - sourceStartUs).coerceAtLeast(100_000L)
    val timelineEndUs: Long get() = timelineStartUs + timelineDurationUs
}

@Serializable
enum class TextAnimationType(val label: String) {
    NONE("None"),
    FADE("Fade"),
    SLIDE_UP("Slide Up"),
    POP("Pop"),
    TYPEWRITER("Typewriter")
}

@Serializable
data class TextOverlayItem(
    val id: String = UUID.randomUUID().toString(),
    val trackIndex: Int = 0,
    val text: String,
    val isCaption: Boolean = false,
    val isWatermark: Boolean = false,
    val startUs: Long = 0L,
    val endUs: Long = 3_000_000L,
    val fontFamilyId: String = "space_grotesk",
    val customFontPath: String? = null,
    val fontSizeSp: Float = 28f,
    val colorArgb: Long = 0xFFF3F5F8L,
    val backgroundArgb: Long = 0x00000000L,
    val animation: TextAnimationType = TextAnimationType.NONE,
    val transform: LayerTransform = LayerTransform(),
    val zOrder: Int = 10
) {
    val durationUs: Long get() = (endUs - startUs).coerceAtLeast(200_000L)
}

@Serializable
data class ImageOverlayItem(
    val id: String = UUID.randomUUID().toString(),
    val assetId: String,
    val label: String,
    val trackIndex: Int = 0,
    val startUs: Long = 0L,
    val endUs: Long = 4_000_000L,
    val transform: LayerTransform = LayerTransform(scale = 0.35f, positionX = 0.28f, positionY = -0.25f),
    val blendMode: LayerBlendMode = LayerBlendMode.NORMAL,
    val mask: MaskConfig = MaskConfig(),
    val isPiP: Boolean = true,
    val zOrder: Int = 5
) {
    val durationUs: Long get() = (endUs - startUs).coerceAtLeast(200_000L)
}

@Serializable
data class BeatMarker(
    val id: String = UUID.randomUUID().toString(),
    val timeUs: Long,
    val label: String = "Beat",
    val isManual: Boolean = true
)

@Serializable
enum class MontageStyle(val label: String) {
    HIGHLIGHT("Highlight"),
    AGGRESSIVE("Aggressive"),
    CINEMATIC("Cinematic"),
    CLUTCH("Clutch")
}

@Serializable
enum class AutoMontageMode(val label: String) {
    NORMAL("Normal Montage"),
    SNIPER("Sniper Montage")
}

@Serializable
data class AutoStudioConfig(
    val style: MontageStyle = MontageStyle.HIGHLIGHT,
    val targetDurationUs: Long = 60_000_000L,
    val musicAssetId: String? = null,
    val musicLabel: String = "No Music",
    val mode: AutoMontageMode = AutoMontageMode.NORMAL
)

@Serializable
enum class ExportResolution(val label: String, val shortEdge: Int) {
    HD_720("720p", 720),
    FHD_1080("1080p", 1080),
    QHD_1440("1440p", 1440),
    UHD_4K("4K", 2160)
}

@Serializable
enum class ExportCodec(val label: String, val mimeType: String) {
    H264("MP4 (H.264)", "video/avc"),
    HEVC("MP4 (H.265 / HEVC)", "video/hevc")
}

@Serializable
enum class BitratePreset(val label: String, val multiplier: Float) {
    LOW("Low", 0.65f),
    MEDIUM("Medium", 1.0f),
    HIGH("High", 1.5f),
    ULTRA("Ultra", 2.2f)
}

@Serializable
data class ExportSettings(
    val aspectRatio: AspectRatio = AspectRatio.RATIO_16_9,
    val resolution: ExportResolution = ExportResolution.FHD_1080,
    val frameRate: Int = 60,
    val bitratePreset: BitratePreset = BitratePreset.HIGH,
    val customBitrateMbps: Float? = null,
    val codec: ExportCodec = ExportCodec.H264,
    val preferHardwareAcceleration: Boolean = true
) {
    fun effectiveVideoBitrateBps(): Int {
        customBitrateMbps?.let { return (it.coerceIn(2f, 120f) * 1_000_000f).toInt() }
        val baseMbps = when (resolution) {
            ExportResolution.HD_720 -> 6f
            ExportResolution.FHD_1080 -> 12f
            ExportResolution.QHD_1440 -> 20f
            ExportResolution.UHD_4K -> 38f
        }
        val fpsScale = if (frameRate >= 50) 1.35f else 1.0f
        val codecScale = if (codec == ExportCodec.HEVC) 0.78f else 1.0f
        return (baseMbps * bitratePreset.multiplier * fpsScale * codecScale * 1_000_000f).toInt()
    }

    fun estimateOutputBytes(durationUs: Long, audioBitrateBps: Int = 192_000): Long {
        val seconds = (durationUs.coerceAtLeast(1_000_000L)) / 1_000_000.0
        val totalBitsPerSec = effectiveVideoBitrateBps().toDouble() + audioBitrateBps.toDouble()
        return ((totalBitsPerSec / 8.0) * seconds * 1.04).toLong()
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ProjectDocument(
    val id: String = UUID.randomUUID().toString(),
    val schemaVersion: Int = CURRENT_PROJECT_SCHEMA_VERSION,
    val name: String,
    val type: ProjectType = ProjectType.EDIT,
    val status: ProjectStatus = ProjectStatus.DRAFT,
    val folderName: String? = null,
    @EncodeDefault val createdAtMs: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAtMs: Long = System.currentTimeMillis(),
    val revision: Long = 1L,
    val commitSeq: Long = 1L,
    val aspectRatio: AspectRatio = AspectRatio.RATIO_16_9,
    val assets: List<MediaAssetRef> = emptyList(),
    val videoClips: List<VideoClip> = emptyList(),
    val audioClips: List<AudioClip> = emptyList(),
    val textOverlays: List<TextOverlayItem> = emptyList(),
    val imageOverlays: List<ImageOverlayItem> = emptyList(),
    val beatMarkers: List<BeatMarker> = emptyList(),
    val autoConfig: AutoStudioConfig = AutoStudioConfig(),
    val exportSettings: ExportSettings = ExportSettings(),
    val lastExportedPath: String? = null,
    val lastExportedSizeBytes: Long = 0L,
    val lastExportedRevision: Long? = null,
    val thumbnailPath: String? = null,
    val montagePlan: com.vyomyn.ai.ghost.edit.MontagePlan? = null,
    val sniperSync: com.vyomyn.ai.ghost.sniper.SniperSyncPlan? = null,
    val gemmaSelection: com.vyomyn.ai.ghost.creative.GemmaSelection? = null,
    val sniperMusicPeaks: List<com.vyomyn.ai.ghost.beat.Small0Peak>? = null,
    val sniperVisualImpacts: List<com.vyomyn.ai.ghost.sniper.SniperImpact> = emptyList(),
    // Only encoding-setting edits may explicitly carry forward an approved editorial revision.
    val montageEncodingRevision: Long? = null,
    val gemmaCreativePlan: com.vyomyn.ai.ghost.creative.GemmaCreativePlan? = null
) {
    val pinnedMontageRevision: Long?
        get() = montagePlan?.revision?.takeIf { it == revision ||
            (montageEncodingRevision == revision && it < revision) }

    val hasPinnedMontage: Boolean get() = pinnedMontageRevision != null

    /** The output frame may change while the project canvas and editorial content remain pinned. */
    fun withExportSettings(settings: ExportSettings, framing: AspectRatio): ProjectDocument {
        if (settings == exportSettings && framing == aspectRatio) return this
        val nextRevision = Math.addExact(revision, 1L)
        val encodingOnly = framing == aspectRatio
        return copy(aspectRatio = framing, exportSettings = settings, revision = nextRevision,
            montageEncodingRevision = nextRevision.takeIf { encodingOnly && hasPinnedMontage },
            updatedAtMs = System.currentTimeMillis())
    }

    val totalDurationUs: Long
        get() {
            val maxVideo = videoClips.maxOfOrNull { it.timelineEndUs } ?: 0L
            val maxAudio = audioClips.maxOfOrNull { it.timelineEndUs } ?: 0L
            val maxText = textOverlays.maxOfOrNull { it.endUs } ?: 0L
            val maxImage = imageOverlays.maxOfOrNull { it.endUs } ?: 0L
            return maxOf(maxVideo, maxAudio, maxText, maxImage)
        }

    val hasMissingAssets: Boolean get() = assets.any { it.isMissing }
}
