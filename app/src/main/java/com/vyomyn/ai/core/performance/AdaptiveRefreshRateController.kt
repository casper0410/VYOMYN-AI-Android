package com.vyomyn.ai.core.performance

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowManager

/**
 * Applies platform-appropriate Adaptive Refresh Rate (ARR) frame-rate hints up to 144 Hz (Audit P4):
 * - On Android 15+ (API 35+): uses View.setRequestedFrameRate(...) voting mechanism
 *   so ARR scales smoothly from idle up to 144 Hz without conflicting window locks.
 * - On Android 10-14 (API 29-34) or non-ARR displays: uses WindowManager.LayoutParams.preferredRefreshRate
 *   only during active interactions and resets to 0f (system default) at idle/export.
 */
object AdaptiveRefreshRateController {

    fun applyPolicyToWindow(
        activity: Activity,
        rootView: View,
        snapshot: ResourcePolicySnapshot
    ) {
        val targetHz = snapshot.targetUiRefreshRateHz

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                rootView.requestedFrameRate = when {
                    targetHz <= 0f -> View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
                    targetHz > 60f -> targetHz
                    else -> View.REQUESTED_FRAME_RATE_CATEGORY_NORMAL
                }
            }
        }

        // Only force Window preferredRefreshRate when not natively managed by Android 15+ ARR
        val shouldApplyWindowHint = Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || !snapshot.hasArrSupport
        if (shouldApplyWindowHint) {
            runCatching {
                val window = activity.window ?: return
                val lp: WindowManager.LayoutParams = window.attributes
                val desiredWindowRate = if (targetHz > 0f) targetHz else 0f
                if (lp.preferredRefreshRate != desiredWindowRate) {
                    lp.preferredRefreshRate = desiredWindowRate
                    window.attributes = lp
                }
            }
        }
    }
}
