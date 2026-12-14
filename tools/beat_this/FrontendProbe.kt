package com.vyomyn.ai.ghost.beat

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Host parity helper. Compile with the app's beat sources, then provide mono 48 kHz f32le and
 * an output path for row-major log-mel f32le. This file is outside the Android source sets. */
fun main(args: Array<String>) {
    require(args.size == 2) { "Usage: FrontendProbe source48k.f32 output-mel.f32" }
    RandomAccessFile(args[0], "r").use { file ->
        require(file.length() % Float.SIZE_BYTES == 0L && file.length() <= 180L * 48000 * Float.SIZE_BYTES)
        val input = file.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length())
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val frontend = Small0Frontend(input.remaining()) { index -> input[index].toDouble() }
        val rows = FloatArray(Small0Output.BINS)
        val buffer = ByteBuffer.allocate(rows.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val writer = buffer.asFloatBuffer()
        val start = System.nanoTime()
        File(args[1]).outputStream().buffered().use { output ->
            for (frame in 0 until frontend.frameCount) {
                frontend.frame(frame, rows, 0)
                writer.clear()
                writer.put(rows)
                output.write(buffer.array())
            }
        }
        println("${frontend.frameCount} frames in ${(System.nanoTime() - start) / 1e9} seconds")
    }
}
