package com.vyomyn.ai.core.performance

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.domain.model.ExportSettings

enum class CodecSupportVerdict {
    HARDWARE_SUPPORTED,
    SOFTWARE_ONLY,
    UNSUPPORTED,
    UNKNOWN_RUNTIME
}

data class CodecCapabilityReport(
    val mimeType: String,
    val hasHardwareEncoder: Boolean,
    val hasHardwareDecoder: Boolean,
    val hasAnyEncoder: Boolean,
    val encoderName: String?,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxBitrateBps: Int,
    val supports1080p60: Boolean,
    val supports1440p60: Boolean,
    val supports4k30: Boolean,
    val supports4k60: Boolean,
    val probedRuntime: Boolean
)

data class DeviceMediaCapabilities(
    val h264: CodecCapabilityReport,
    val hevc: CodecCapabilityReport,
    val deviceModel: String,
    val sdkInt: Int
) {
    /**
     * Exact `(width, height, fps, bitrateBps)` hardware/software capability probe (Audit X3).
     * Never fabricates AVC capability when no encoder is probed, and never reuses 1080p60 for 1440p60.
     */
    fun evaluateExportConfiguration(settings: ExportSettings): CodecSupportVerdict {
        val (w, h) = settings.aspectRatio.resolveDimensions(settings.resolution.shortEdge)
        val bitrate = settings.effectiveVideoBitrateBps()
        return evaluateExact(settings.codec, w, h, settings.frameRate, bitrate)
    }

    fun evaluateExact(
        codec: ExportCodec,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int
    ): CodecSupportVerdict {
        val report = when (codec) {
            ExportCodec.H264 -> h264
            ExportCodec.HEVC -> hevc
        }
        if (!report.probedRuntime) return CodecSupportVerdict.UNKNOWN_RUNTIME
        if (!report.hasAnyEncoder) return CodecSupportVerdict.UNSUPPORTED

        val directCheck = HardwareCapabilityInspector.probeExactSizeRateBitrate(
            mime = codec.mimeType,
            width = width,
            height = height,
            fps = fps,
            bitrateBps = bitrateBps
        )
        if (directCheck != null) return directCheck

        // Fallback to cached bounds if MediaCodecList is unavailable (e.g. unit test fixture)
        val fitsBounds = maxOf(width, height) <= maxOf(report.maxWidth, report.maxHeight) &&
            minOf(width, height) <= minOf(report.maxWidth, report.maxHeight)
        val fitsBitrate = report.maxBitrateBps <= 0 || bitrateBps <= report.maxBitrateBps
        if (!fitsBounds || !fitsBitrate) return CodecSupportVerdict.UNSUPPORTED

        val shortEdge = minOf(width, height)
        val rateSupported = when {
            shortEdge >= 2160 -> if (fps >= 50) report.supports4k60 else report.supports4k30
            shortEdge >= 1440 -> if (fps >= 50) report.supports1440p60 else true
            shortEdge >= 1080 -> if (fps >= 50) report.supports1080p60 else true
            else -> true
        }
        if (!rateSupported) return CodecSupportVerdict.UNSUPPORTED
        return if (report.hasHardwareEncoder) CodecSupportVerdict.HARDWARE_SUPPORTED else CodecSupportVerdict.SOFTWARE_ONLY
    }

    fun isExportCombinationSupported(
        codec: ExportCodec,
        resolution: ExportResolution,
        fps: Int,
        aspectRatio: AspectRatio,
        bitrateBps: Int = ExportSettings(aspectRatio, resolution, fps, codec = codec).effectiveVideoBitrateBps()
    ): Boolean {
        val (w, h) = aspectRatio.resolveDimensions(resolution.shortEdge)
        val verdict = evaluateExact(codec, w, h, fps, bitrateBps)
        return verdict == CodecSupportVerdict.HARDWARE_SUPPORTED || verdict == CodecSupportVerdict.SOFTWARE_ONLY
    }
}

/**
 * Inspects real Android MediaCodecList hardware encoder/decoder capabilities at runtime (Audit X3).
 * Never fabricates codec support; probes exact `(width, height, fps, bitrate)` on real encoders.
 */
object HardwareCapabilityInspector {

    fun inspect(): DeviceMediaCapabilities {
        val codecs = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList()
        }.getOrDefault(emptyList())

        val probed = codecs.isNotEmpty()
        return DeviceMediaCapabilities(
            h264 = inspectMime(codecs, "video/avc", probed),
            hevc = inspectMime(codecs, "video/hevc", probed),
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    fun probeExactSizeRateBitrate(
        mime: String,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int
    ): CodecSupportVerdict? {
        val codecs = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList()
        }.getOrDefault(emptyList())
        if (codecs.isEmpty()) return null

        val matchingEncoders = codecs.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        if (matchingEncoders.isEmpty()) return CodecSupportVerdict.UNSUPPORTED

        var swSupported = false
        for (encoder in matchingEncoders) {
            val videoCaps = runCatching { encoder.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
                ?: continue
            val sizeAndRateOk = runCatching {
                videoCaps.areSizeAndRateSupported(width, height, fps.toDouble())
            }.getOrDefault(false)
            val bitrateOk = runCatching {
                videoCaps.bitrateRange.contains(bitrateBps)
            }.getOrDefault(true)
            if (sizeAndRateOk && bitrateOk) {
                if (isHardwareAccelerated(encoder)) {
                    return CodecSupportVerdict.HARDWARE_SUPPORTED
                } else {
                    swSupported = true
                }
            }
        }
        return if (swSupported) CodecSupportVerdict.SOFTWARE_ONLY else CodecSupportVerdict.UNSUPPORTED
    }

    /** Queries coded dimensions and advertised throughput. Opening the selected decoder
     * in the required color format and decoding a source remain separate checks. */
    fun probeExactDecode(mime: String, codedWidth: Int, codedHeight: Int, fps: Int): CodecSupportVerdict {
        require(mime.startsWith("video/") && codedWidth > 0 && codedHeight > 0 && fps > 0)
        val codecs = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
        if (codecs.isNullOrEmpty()) return CodecSupportVerdict.UNKNOWN_RUNTIME
        var software = false
        for (decoder in codecs) {
            if (decoder.isEncoder || decoder.isAlias || mime !in decoder.supportedTypes) continue
            val supported = runCatching {
                decoder.getCapabilitiesForType(mime).videoCapabilities
                    ?.areSizeAndRateSupported(codedWidth, codedHeight, fps.toDouble()) == true
            }.getOrDefault(false)
            if (!supported) continue
            if (isHardwareAccelerated(decoder)) return CodecSupportVerdict.HARDWARE_SUPPORTED
            software = true
        }
        return if (software) CodecSupportVerdict.SOFTWARE_ONLY else CodecSupportVerdict.UNSUPPORTED
    }

    private fun inspectMime(
        codecs: List<MediaCodecInfo>,
        mime: String,
        probed: Boolean
    ): CodecCapabilityReport {
        val matchingEncoders = codecs.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        val matchingDecoders = codecs.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }

        val hwEncoders = matchingEncoders.filter { isHardwareAccelerated(it) }
        val hwDecoders = matchingDecoders.filter { isHardwareAccelerated(it) }

        val bestEncoder = hwEncoders.firstOrNull() ?: matchingEncoders.firstOrNull()
        val videoCaps = bestEncoder?.let {
            runCatching { it.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
        }

        val maxW = videoCaps?.supportedWidths?.upper ?: 0
        val maxH = videoCaps?.supportedHeights?.upper ?: 0
        val maxBitrate = videoCaps?.bitrateRange?.upper ?: 0

        val supports1080p60 = videoCaps?.let { runCatching { it.areSizeAndRateSupported(1920, 1080, 60.0) }.getOrDefault(false) } ?: false
        val supports1440p60 = videoCaps?.let { runCatching { it.areSizeAndRateSupported(2560, 1440, 60.0) }.getOrDefault(false) } ?: false
        val supports4k30 = videoCaps?.let { runCatching { it.areSizeAndRateSupported(3840, 2160, 30.0) }.getOrDefault(false) } ?: false
        val supports4k60 = videoCaps?.let { runCatching { it.areSizeAndRateSupported(3840, 2160, 60.0) }.getOrDefault(false) } ?: false

        return CodecCapabilityReport(
            mimeType = mime,
            hasHardwareEncoder = hwEncoders.isNotEmpty(),
            hasHardwareDecoder = hwDecoders.isNotEmpty(),
            hasAnyEncoder = matchingEncoders.isNotEmpty(),
            encoderName = bestEncoder?.name,
            maxWidth = maxW,
            maxHeight = maxH,
            maxBitrateBps = maxBitrate,
            supports1080p60 = supports1080p60,
            supports1440p60 = supports1440p60,
            supports4k30 = supports4k30,
            supports4k60 = supports4k60,
            probedRuntime = probed
        )
    }

    private fun isHardwareAccelerated(info: MediaCodecInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            val lower = info.name.lowercase()
            !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
        }
    }
}
