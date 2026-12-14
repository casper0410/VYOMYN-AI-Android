package com.vyomyn.ai.media.timeline

import androidx.media3.common.MediaItem
import com.vyomyn.ai.domain.model.VideoClip

/** Both consumers must use the same half-open microsecond boundaries, including VFR cuts. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun VideoClip.mediaRange(): MediaItem.ClippingConfiguration =
    MediaItem.ClippingConfiguration.Builder()
        .setStartPositionUs(sourceStartUs)
        .setEndPositionUs(sourceEndUs)
        .build()
