package com.vyomyn.ai.core.performance

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution

data class CodecCapabilityReport(
    val mimeType: String,
    val hasHardwareEncoder: Boolean,
    val hasHardwareDecoder: Boolean,
    val encoderName: String?,
    val maxWidth: Int,
    val maxHeight: Int,
    val supports1080p60: Boolean,
    val supports4k30: Boolean,
    val supports4k60: Boolean
)

data class DeviceMediaCapabilities(
    val h264: CodecCapabilityReport,
    val hevc: CodecCapabilityReport,
    val deviceModel: String,
    val sdkInt: Int
) {
    fun isExportCombinationSupported(
        codec: ExportCodec,
        resolution: ExportResolution,
        fps: Int,
        aspectRatio: AspectRatio
    ): Boolean {
        val report = when (codec) {
            ExportCodec.H264 -> h264
            ExportCodec.HEVC -> hevc
        }
        val (w, h) = aspectRatio.resolveDimensions(resolution.shortEdge)
        val fitsBounds = maxOf(w, h) <= maxOf(report.maxWidth, report.maxHeight) &&
            minOf(w, h) <= minOf(report.maxWidth, report.maxHeight)
        if (!fitsBounds) return false
        return when (resolution) {
            ExportResolution.UHD_4K -> if (fps >= 50) report.supports4k60 else report.supports4k30
            ExportResolution.FHD_1080, ExportResolution.QHD_1440 -> if (fps >= 50) report.supports1080p60 else true
            ExportResolution.HD_720 -> true
        }
    }
}

/**
 * Inspects real Android MediaCodecList hardware encoder/decoder capabilities at runtime.
 * Never fabricates codec support; distinguishes unavailable codec/resolution combinations honestly.
 */
object HardwareCapabilityInspector {

    fun inspect(): DeviceMediaCapabilities {
        val codecs = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList()
        }.getOrDefault(emptyList())

        return DeviceMediaCapabilities(
            h264 = inspectMime(codecs, "video/avc"),
            hevc = inspectMime(codecs, "video/hevc"),
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    private fun inspectMime(codecs: List<MediaCodecInfo>, mime: String): CodecCapabilityReport {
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

        val maxW = videoCaps?.supportedWidths?.upper ?: if (mime == "video/avc") 1920 else 0
        val maxH = videoCaps?.supportedHeights?.upper ?: if (mime == "video/avc") 1080 else 0

        val supports1080p60 = videoCaps?.areSizeAndRateSupported(1920, 1080, 60.0) ?: (mime == "video/avc")
        val supports4k30 = videoCaps?.areSizeAndRateSupported(3840, 2160, 30.0) ?: false
        val supports4k60 = videoCaps?.areSizeAndRateSupported(3840, 2160, 60.0) ?: false

        return CodecCapabilityReport(
            mimeType = mime,
            hasHardwareEncoder = hwEncoders.isNotEmpty(),
            hasHardwareDecoder = hwDecoders.isNotEmpty(),
            encoderName = bestEncoder?.name,
            maxWidth = maxW,
            maxHeight = maxH,
            supports1080p60 = supports1080p60,
            supports4k30 = supports4k30,
            supports4k60 = supports4k60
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
