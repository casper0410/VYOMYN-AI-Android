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
