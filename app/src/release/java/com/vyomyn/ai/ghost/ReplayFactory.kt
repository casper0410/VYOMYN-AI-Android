package com.vyomyn.ai.ghost

import android.content.Context
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.data.storage.ProjectStorageManager
import com.vyomyn.ai.ghost.api.ReplayAnalyzer

@Suppress("UNUSED_PARAMETER")
internal fun replayAnalyzer(context: Context, storage: ProjectStorageManager, policy: ResourcePolicyManager): ReplayAnalyzer? = null

@Suppress("UNUSED_PARAMETER")
internal fun verifyReplay(scan: com.vyomyn.ai.ghost.api.ReplayEvidence): Unit =
    error("Replay analysis is disabled in this build.")

@Suppress("UNUSED_PARAMETER")
internal fun detectSniperImpacts(context: Context, video: com.vyomyn.ai.domain.model.MediaAssetRef,
                                 plan: com.vyomyn.ai.ghost.edit.MontagePlan, presentation: LongArray,
                                 excludedCounters: List<com.vyomyn.ai.ghost.api.CounterChange>,
                                 check: () -> Unit): List<com.vyomyn.ai.ghost.sniper.SniperImpact> = emptyList()

@Suppress("UNUSED_PARAMETER")
internal fun readGemmaFrames(context: Context, video: com.vyomyn.ai.domain.model.MediaAssetRef,
                             frames: List<com.vyomyn.ai.ghost.creative.StoryFrame>,
                             check: () -> Unit): List<com.vyomyn.ai.ghost.creative.StoryImage> =
    error("Replay storyboard extraction is disabled in this build.")
