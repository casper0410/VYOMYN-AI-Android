package com.vyomyn.ai.processing.jobs

import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.media.audio.StreamingPcm

internal object ExportBudget {
    const val RESERVE = com.vyomyn.ai.core.performance.MEDIA_STORAGE_RESERVE

    fun requiredBytes(doc: ProjectDocument): Long {
        val output = doc.exportSettings.estimateOutputBytes(doc.totalDurationUs)
        if (com.vyomyn.ai.media.audio.MontageAudio.active(doc)) {
            val wav = 44L + StreamingPcm.framesFor(doc.totalDurationUs)*4
            return RESERVE + maxOf(output + wav, com.vyomyn.ai.media.audio.MontageAudio.workspace(doc))
        }
        val frames = if (doc.audioClips.any { !it.muted }) StreamingPcm.framesFor(doc.totalDurationUs) else 0L
        val wav = if (frames == 0L) 0L else 44 + frames * 4
        // Float scratch is deleted before Transformer starts. Reverse intermediates persist.
        val scratch = (frames + StreamingPcm.BLOCK - 1) / StreamingPcm.BLOCK * StreamingPcm.BLOCK * 8
        var bytes = Math.addExact(RESERVE + wav, maxOf(output, scratch))
        for (clip in doc.videoClips) {
            if (clip.isReversed && !clip.isFreezeFrame) {
                bytes = Math.addExact(bytes, Math.multiplyExact(clip.sourceDurationUs, 4L)) // 32 Mbps
            }
        }
        return bytes
    }
}
