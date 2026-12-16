package com.vyomyn.ai.ghost

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit physical-device probes. Install the pinned E4B through the local model picker first. */
@RunWith(AndroidJUnit4::class)
class GemmaRuntimeProbeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val model = File(context.filesDir, "ghost/gemma/gemma-4-E4B-it.litertlm")
    private val gpu = InstrumentationRegistry.getArguments().getString("gemmaBackend") == "gpu"

    private fun engine(audio: Boolean): Engine {
        check(model.isFile) { "Install the pinned E4B in the target app first." }
        val backend = if (gpu) Backend.GPU() else Backend.CPU()
        return Engine(EngineConfig(modelPath = model.absolutePath, backend = backend,
            visionBackend = backend.takeUnless { audio }, audioBackend = backend.takeIf { audio },
            maxNumTokens = 2048, maxNumImages = if (audio) null else 3, cacheDir = context.cacheDir.absolutePath))
    }

    private fun image(color: Int): Content.ImageBytes {
        val bitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return Content.ImageBytes(bytes.toByteArray())
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun changesInVisualOrderChangeTheStructuredAnswer() {
        val start = SystemClock.elapsedRealtime()
        engine(audio = false).use { runtime ->
            runtime.initialize()
            val red = image(Color.RED)
            val blue = image(Color.BLUE)
            val green = image(Color.GREEN)
            val prompt = Content.Text("Return only JSON with key colors, an array of the dominant colors in image order.")
            val cases = listOf(listOf(red) to listOf("red"), listOf(blue, red, green) to listOf("blue", "red", "green"),
                listOf(green, blue, red) to listOf("green", "blue", "red"))
            for ((images, expected) in cases) {
                runtime.createConversation().use { conversation ->
                    val observed = conversation.sendMessage(Contents.of(listOf(prompt) + images),
                        maxOutputToken = 80, thinkingConfig = ThinkingConfig(enableThinking = false)).toString()
                    Log.i("GhostGemmaProbe", "GPU=$gpu visual=$observed")
                    assertEquals(expected, Regex("red|blue|green").findAll(observed.lowercase()).map { it.value }.toList())
                }
            }
        }
        Log.i("GhostGemmaProbe", "GPU=$gpu vision elapsedMs=${SystemClock.elapsedRealtime() - start}")
    }

    @Test fun audioPayloadProducesAnAudioGroundedAnswer() {
        val samples = 24_000
        val pcm = ByteBuffer.allocate(44 + 2 * samples).order(ByteOrder.LITTLE_ENDIAN)
        pcm.put("RIFF".toByteArray()).putInt(36 + 2 * samples).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(2 * samples)
        for (i in 0 until samples) {
            val sample = if (i % 8000 < 2300) sin(2 * PI * 480 * i / 16_000) * 14_000 else 0.0
            pcm.putShort(sample.toInt().toShort())
        }
        engine(audio = true).use { runtime ->
            runtime.initialize()
            runtime.createConversation().use { conversation ->
                val observed = conversation.sendMessage(Contents.of(Content.AudioBytes(pcm.array()),
                    Content.Text("Is the clip speech or repeated beeps? Describe the audio briefly.")),
                    maxOutputToken = 60, thinkingConfig = ThinkingConfig(enableThinking = false)).toString()
                Log.i("GhostGemmaProbe", "GPU=$gpu audio=$observed")
                assertTrue(observed.contains("beep", true) || observed.contains("tone", true))
            }
        }
    }
}
