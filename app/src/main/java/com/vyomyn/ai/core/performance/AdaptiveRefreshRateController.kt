package com.vyomyn.ai.core.performance

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowManager

/**
 * Applies platform-appropriate Adaptive Refresh Rate (ARR) frame-rate hints up to 144 Hz:
 * - On Android 15+ (API 35+): uses View.setRequestedFrameRate(...) voting mechanism
 *   (specific rate or REQUESTED_FRAME_RATE_CATEGORY_HIGH / DEFAULT) so ARR scales seamlessly.
 * - On Android 10–14 (API 29–34): uses WindowManager.LayoutParams.preferredRefreshRate
 *   only during active high-responsiveness interactions and resets to 0f (system default) at idle.
 */
object AdaptiveRefreshRateController {

    fun applyPolicyToWindow(
        activity: Activity,
        rootView: View,
        snapshot: ResourcePolicySnapshot
    ) {
        val targetHz = snapshot.targetUiRefreshRateHz

        // Android 15+ View frame-rate voting API
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                when {
                    targetHz <= 0f -> {
                        rootView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
                    }
                    targetHz > 60f -> {
                        rootView.requestedFrameRate = targetHz
                    }
                    else -> {
                        rootView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_NORMAL
                    }
                }
            }
        }

        // Window preferredRefreshRate hint for API 29-34 and non-ARR high-refresh displays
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
