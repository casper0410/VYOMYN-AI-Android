package com.vyomyn.ai.ghost.beat

import android.content.Context

/** Default build. No ONNX model or runtime goes in this APK. */
@Suppress("UNUSED_PARAMETER")
internal object Small0Music {
    const val enabled = false

    fun analyze(context: Context, bus: StereoBus, pcmSha256: String,
                check: () -> Unit): List<Small0Peak>? = null
}
