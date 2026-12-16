package com.vyomyn.ai.ghost.beat

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.vyomyn.ai.feature.diagnostics.BenchmarkTrace
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Opt-in CPU inference. Audio and session work are bounded by the montage media gate. */
internal object Small0Music {
    const val enabled = true
    private const val PATH = "beat_this/small0-768-int8.onnx"
    private const val MODEL_SHA = "740a05d5c4525514a299539fef6e76b3c3a62d152629f5daf5348e9d66035a62"
    private const val MODEL_BYTES = 4_794_569
    private const val RATE = 48_000
    private data class Cached(val pcmSha256: String, val frames: Int, val peaks: List<Small0Peak>?)
    // A single in-process result lets Normal Studio preview/export share the same cues.
    // Sniper Studio also stores its original model peaks with the validated project.
    @Volatile private var cached: Cached? = null

    fun analyze(context: Context, bus: StereoBus, pcmSha256: String,
                check: () -> Unit): List<Small0Peak>? {
        check()
        if (bus.frames !in (4 * RATE)..(180 * RATE)) { BenchmarkTrace.hit("Small0.skipped.duration"); return null }
        cached?.takeIf { it.pcmSha256 == pcmSha256 && it.frames == bus.frames }?.let {
            BenchmarkTrace.hit("Small0.cached", "peaks=" + (it.peaks?.size ?: -1)); return it.peaks
        }
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        if (memory.lowMemory || memory.availMem - memory.threshold < 256L * 1024 * 1024) {
            BenchmarkTrace.hit("Small0.skipped.memory"); return null
        }
        val result = try {
            BenchmarkTrace.hit("Small0.inference.started")
            infer(context, bus, check).also { BenchmarkTrace.hit("Small0.inference.completed", "peaks=" + it.size) }
        } catch (exception: IOException) {
            fallback(exception, check)
        } catch (exception: OrtException) {
            fallback(exception, check)
        } catch (exception: LinkageError) {
            fallback(exception, check)
        } catch (exception: IllegalArgumentException) {
            fallback(exception, check)
        }
        check()
        cached = Cached(pcmSha256, bus.frames, result)
        return result
    }

    private fun fallback(problem: Throwable, check: () -> Unit): Nothing? {
        check()
        BenchmarkTrace.hit("Small0.fallback", problem.javaClass.simpleName)
        Log.w("Small0Music", "Small0 unavailable. Using BeatSync DSP (${problem.javaClass.simpleName}).")
        return null
    }

    private fun infer(context: Context, bus: StereoBus, check: () -> Unit): List<Small0Peak> {
        val model = ByteArray(MODEL_BYTES)
        DataInputStream(context.assets.open(PATH)).use {
            it.readFully(model)
            require(it.read() < 0)
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(model).joinToString("") { "%02x".format(it) }
        require(hash == MODEL_SHA)
        val env = OrtEnvironment.getEnvironment()
        val frontend = Small0Frontend(bus.frames, bus::mono)
        val rows = Small0Output.FRAMES
        val melBins = Small0Output.BINS
        val left = Small0Output.BORDER
        val core = Small0Output.CORE
        val window = FloatArray(rows * melBins)
        val output = FloatArray(frontend.frameCount * 2)
        val direct = ByteBuffer.allocateDirect(window.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        val shape = longArrayOf(1, rows.toLong(), melBins.toLong())
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            options.setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_WARNING)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            env.createSession(model, options).use { session ->
                for (start in 0 until frontend.frameCount step core) {
                    check()
                    var firstRow = 0
                    if (start != 0) {
                        System.arraycopy(window, core * melBins, window, 0, (rows-core) * melBins)
                        firstRow = rows-core
                    }
                    for (row in firstRow until rows) {
                        if (row % 16 == 0) check()
                        frontend.frame(start - left + row, window, row * melBins)
                    }
                    direct.clear()
                    direct.put(window).flip()
                    OnnxTensor.createTensor(env, direct, shape).use { input ->
                        session.run(mapOf("logmel" to input)).use { result ->
                            val tensor = requireNotNull(result[0] as? OnnxTensor) { "Invalid Small0 output tensor" }
                            val buffer = requireNotNull(tensor.floatBuffer)
                            require(buffer.remaining() == rows * 2)
                            buffer.position(left * 2)
                            buffer.get(output, start * 2, minOf(core, frontend.frameCount-start) * 2)
                        }
                    }
                    check()
                }
            }
        }
        return Small0Output.peaks(output).filter { it.frame * 960L < bus.frames }
    }
}
