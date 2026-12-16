package com.vyomyn.ai.ghost.beat

import java.io.File
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs

/** Local fixture only. Compile alongside BeatSync.kt. Arguments are mono 16 kHz
 * little-endian float PCM and the original Step 53 results directory. */
fun main(args: Array<String>) {
    val dir = File(args[1])
    File(args[0]).inputStream().channel.use { file ->
        val samples = file.map(FileChannel.MapMode.READ_ONLY,0,file.size())
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val pulse = requireNotNull(BeatSync.pulse(samples.limit(),{}) { samples[it].toDouble() })
        val targets = listOf("events","transitions").flatMap { name ->
            val rows = dir.resolve("$name.csv").readLines()
            val i = rows.first().split(",").indexOf("target_tick")
            rows.drop(1).map { BeatSync.Target(it.split(",")[i].toLong(),name=="events") }
        }
        check(targets.count { it.candidate }==40 && targets.size==66)
        val plan = requireNotNull(BeatSync.plan(pulse.cues,targets,114.5,119.0,{}))
        val expected = dir.resolve("warp.csv").readLines().drop(1).map { it.split(",")[1].toLong() }
        check(expected.size == plan.ticks.size)
        val delta = expected.indices.maxOf { abs(expected[it]-plan.ticks[it]) }
        println("BPM ${pulse.bpm}, ACF ${pulse.score}, ${expected.size} knots, maximum error $delta ticks")
        check(pulse.bpm == 122.0 && delta==0L)
    }
}
