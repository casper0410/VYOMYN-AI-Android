package com.vyomyn.ai.media.audio

import com.vyomyn.ai.domain.model.ProjectDocument

internal fun pinnedMontageAudioActive(doc:ProjectDocument)=doc.hasPinnedMontage &&
    (doc.audioClips.isNotEmpty() || doc.assets.any { it.id==doc.montagePlan?.assetId && it.hasAudio })
