package com.vyomyn.ai.ghost

import android.content.res.AssetManager
import com.vyomyn.ai.ghost.v1.CounterNetRead
import com.vyomyn.ai.ghost.v1.CounterNetV3Contract
import com.vyomyn.ai.ghost.v1.CounterNetV3Port
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

/** One instance per scan. Buffers and the interpreter stay on the scanner worker. */
internal class CounterNet(assets: AssetManager) : CounterNetV3Port {
    companion object {
        const val SHA = CounterNetV3Contract.SHA256
        const val SIGNATURE = CounterNetV3Contract.SIGNATURE
        val sizes = CounterNetV3Contract.headSizes

        fun decode(logits: Map<String, Array<FloatArray>>): Pair<Int, Int> {
            fun digit(name: String): Int {
                val head = logits.getValue(name).single()
                require(head.size == sizes[name] && head.all { it.isFinite() })
                return head.indices.maxBy { head[it] }
            }
            val layout = digit("length")
            val value = if (layout == 0) digit("centre") else 10 * digit("left") + digit("right")
            return value to layout
        }
    }

    private val input = ByteBuffer.allocateDirect(RGB_SIZE * 4).order(ByteOrder.nativeOrder())
    private val inputs = mapOf(CounterNetV3Contract.INPUT to input)
    val logits = sizes.mapValues { arrayOf(FloatArray(it.value)) }
    private val pixels = CounterPixels()
    private val interpreter: Interpreter

    init {
        val bytes = assets.open("counternet_v03_fp32.tflite").use { it.readBytes() }
        check(MessageDigest.getInstance("SHA-256").digest(bytes).hex() == SHA) { "CounterNet hash mismatch" }
        val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        model.put(bytes).rewind()
        val runtime = Interpreter(model, Interpreter.Options().setNumThreads(1).setUseXNNPACK(false))
        try {
            runtime.allocateTensors()
            check(SIGNATURE in runtime.signatureKeys)
            check(runtime.getSignatureInputs(SIGNATURE).toList() == listOf(CounterNetV3Contract.INPUT))
            val rgb = runtime.getInputTensorFromSignature(CounterNetV3Contract.INPUT, SIGNATURE)
            check(rgb.dataType() == DataType.FLOAT32 && rgb.shape().contentEquals(intArrayOf(1, CounterNetV3Contract.HEIGHT, CounterNetV3Contract.WIDTH, 3)))
            check(runtime.getSignatureOutputs(SIGNATURE).toSet() == sizes.keys)
            sizes.forEach { (name, size) ->
                val tensor = runtime.getOutputTensorFromSignature(name, SIGNATURE)
                check(tensor.dataType() == DataType.FLOAT32 && tensor.shape().contentEquals(intArrayOf(1, size)))
            }
            interpreter = runtime
        } catch (failure: Throwable) {
            runtime.close()
            throw failure
        }
    }

    fun infer(rgb: ByteArray): Pair<Int, Int> {
        pixels.normalize(rgb, input)
        interpreter.runSignature(inputs, logits, SIGNATURE)
        return decode(logits)
    }

    fun margin(layout: Int): Double {
        fun head(name: String): Double {
            val values=logits.getValue(name).single()
            require(values.all { it.isFinite() })
            val best=values.indices.maxBy { values[it] }
            return (values[best]-values.indices.filter { it!=best }.maxOf { values[it] }).toDouble()
        }
        return minOf(head("length"),if(layout==0) head("centre") else minOf(head("left"),head("right")))
    }

    fun hasReliableRead(layout: Int): Boolean {
        fun confident(name: String): Boolean {
            val values = logits.getValue(name).single()
            val best = values.indices.maxBy { values[it] }
            return values.indices.all { it == best || values[best] - values[it] >= 1f }
        }
        return confident("length") && if (layout == 0) confident("centre")
            else confident("left") && confident("right")
    }

    override fun read(rgb: ByteArray): CounterNetRead {
        val (value, layout) = infer(rgb)
        return CounterNetRead(value, layout, hasReliableRead(layout))
    }

    override fun close() = interpreter.close()
}
