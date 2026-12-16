package com.vyomyn.ai

import com.vyomyn.ai.media.audio.StreamingPcm
import com.vyomyn.ai.domain.model.AudioClip
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.processing.jobs.ExportBudget
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private inline fun temporary(block: (File) -> Unit) {
    val dir = Files.createTempDirectory("mix-test").toFile()
    try {
        block(File(dir, "mix.wav"))
    } finally {
        dir.deleteRecursively()
    }
}

private fun RandomAccessFile.sample(frame: Long, channel: Int = 0): Float {
    seek(44 + frame * 4 + channel * 2)
    return java.lang.Short.reverseBytes(readShort()) / 32767f
}

class StreamingPcmTest {
    companion object {
        fun verifyOverlap() = temporary { wav ->
            StreamingPcm.render(wav, 20_000_000) { mixer ->
                for ((start, count, value) in listOf(Triple(0, 20, .25f), Triple(5, 5, .35f))) {
                    val track = mixer.Track(48000, 1, 0, count * 1000000L, start * 1000000L, 1f)
                    val second = ByteBuffer.allocate(48000 * 4)
                    repeat(48000) { second.putFloat(value) }
                    repeat(count) { track.accept(second.apply { rewind() }, it * 1000000L, true) }
                    track.finish()
                }
            }
            RandomAccessFile(wav, "r").use { f ->
                for (channel in 0..1) {
                    check(abs(f.sample(96000, channel) - .25f) < .0001f)
                    check(abs(f.sample(336000, channel) - .60f) < .0001f)
                    check(abs(f.sample(576000, channel) - .25f) < .0001f)
                }
            }
        }
    }

    @Test fun absoluteTrimGapAndFade() = temporary { wav ->
        StreamingPcm.render(wav, 1_000_000) { mixer ->
            val track = mixer.Track(48000, 1, 20000, 100000, 100000, 2f, 10000, 10000)
            val pcm = ByteBuffer.allocate(1920 * 2)
            repeat(1920) { pcm.putShort(8192) }
            track.accept(pcm.apply { rewind() }, 0, false)
            track.accept(pcm.apply { rewind() }, 80000, false)
            track.finish()
        }
        RandomAccessFile(wav, "r").use { f ->
            check(f.sample(4800) == 0f && abs(f.sample(5040) - .25f) < .0001f)
            check(f.sample(5759) > .49f && f.sample(5760) == 0f)
            check(f.sample(7679) == 0f && f.sample(7680) > .49f)
            check(abs(f.sample(9360) - .25f) < .0001f && f.sample(9600) == 0f)
        }
    }

    @Test fun resamplingIndependentOfPacketSize() = temporary { wav ->
        fun render(size: Int) {
            StreamingPcm.render(wav, 1_000_000) { mixer ->
                val track = mixer.Track(44100, 1, 0, 1000000, 0, 1f)
                for (first in 0 until 44100 step size) {
                    val pcm = ByteBuffer.allocate(minOf(size, 44100 - first) * 4)
                    while (pcm.hasRemaining()) pcm.putFloat(((first + pcm.position() / 4) % 13) / 16f)
                    track.accept(pcm.apply { flip() }, first * 1000000L / 44100, true)
                }
                track.finish()
            }
        }
        render(44100)
        val reference = wav.readBytes()
        render(997)
        check(reference.contentEquals(wav.readBytes()))
        RandomAccessFile(wav, "r").use { check(abs(it.sample(1) - .91875f / 16) < .0001f) }
    }

    @Test fun cancelDuringMixOrWavAndFailDuringDecode() = temporary { wav ->
        for (abort in listOf(2, 9, -1)) {
            var calls = 0
            val failure = runCatching {
                StreamingPcm.render(wav, 1000000, { if (++calls == abort) throw InterruptedException() }) { mixer ->
                    val track = mixer.Track(48000, 1, 0, 1000000, 0, 1f)
                    track.accept(ByteBuffer.allocate(96000), 0, false)
                    if (abort < 0) error("decoder")
                    track.finish()
                }
            }.exceptionOrNull()
            check(if (abort < 0) failure?.message == "decoder" else failure is InterruptedException)
            check(wav.parentFile!!.list()!!.isEmpty())
        }
        check(runCatching { StreamingPcm.framesFor(24L * 3600 * 1000000) }.isFailure)
    }

    @Test fun budgetAccountsForScratchWavAndFinalFileLifetimes() {
        val clip = AudioClip(assetId = "a", label = "music", sourceEndUs = 407739396L)
        val doc = ProjectDocument(name = "storage", audioClips = listOf(clip))
        val frames = StreamingPcm.framesFor(doc.totalDurationUs)
        check(frames == 19571491L)
        val output = doc.exportSettings.estimateOutputBytes(doc.totalDurationUs)
        val muted = doc.copy(audioClips = listOf(clip.copy(muted = true)))
        check(ExportBudget.requiredBytes(muted) == ExportBudget.RESERVE + output)
        val active = ExportBudget.requiredBytes(doc)
        check(active >= ExportBudget.RESERVE + 44 + 4 * frames + maxOf(output, 8 * frames))
        check(active == ExportBudget.requiredBytes(doc.copy(audioClips = listOf(clip, clip.copy(id = "b")))))
    }

    @Test fun longStereoRecordingUnder256MiB() {
        // Isolate the heap cap from Robolectric and the Gradle worker.
        val paths = listOf(LongMix::class.java, StreamingPcm::class.java, Unit::class.java)
            .map { File(it.protectionDomain.codeSource.location.toURI()).path }.distinct()
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-Xmx256m",
            "-cp", paths.joinToString(File.pathSeparator), LongMix::class.java.name
        ).inheritIO().start()
        try {
            check(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0)
        } finally {
            process.destroyForcibly()
        }
    }
}

object LongMix {
    @JvmStatic fun main(args: Array<String>) = temporary { wav ->
        check(Runtime.getRuntime().maxMemory() <= 256L * 1024 * 1024)
        val seconds = 721 // beyond old ten minute truncation and a single 256 MiB float allocation
        val packet = ByteBuffer.allocate(48000 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(48000) { packet.putShort(8192).putShort(-16384) }
        val duration = seconds * 1000000L
        StreamingPcm.render(wav, duration) { mixer ->
            val track = mixer.Track(48000, 2, 0, duration, 0, 1f)
            repeat(seconds) { track.accept(packet.apply { rewind() }, it * 1000000L, false) }
            track.finish()
        }
        check(wav.length() == 44 + seconds * 192000L)
        RandomAccessFile(wav, "r").use { f ->
            f.seek(40)
            check(Integer.reverseBytes(f.readInt()) == seconds * 192000)
            for (at in listOf(0L, 8191L, 8192L, 19571472L, seconds * 48000L - 1)) {
                check(abs(f.sample(at) - .25f) < .0001f && abs(f.sample(at, 1) + .5f) < .0001f)
            }
        }
        check(wav.parentFile!!.list()!!.size == 1)
        println("Verified ${wav.length()} bytes, 721 s stereo, heap ceiling ${Runtime.getRuntime().maxMemory()}")
    }
}
