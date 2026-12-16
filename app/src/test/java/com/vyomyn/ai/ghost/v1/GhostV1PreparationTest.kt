package com.vyomyn.ai.ghost.v1

import com.vyomyn.ai.ghost.edit.MontageSpan
import com.vyomyn.ai.media.export.ExportCancelReason
import com.vyomyn.ai.media.export.ExportCancellationToken
import com.vyomyn.ai.media.export.OutputPacing
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GhostV1PreparationTest {
    @Test fun exact120To60UsesPresentationTimeAndRetainsFinalAudioClock() {
        val source = LongArray(240) { it * 1_000_000L / 120 }
        val schedule = V1FrameSchedule(source, listOf(MontageSpan(0, 12_000_000, emptyList())), 2_000_000)
        val output = schedule.frames().toList()
        assertEquals(120, output.size)
        assertEquals(source[238], output.last().sourcePtsUs)
        for ((i, frame) in output.withIndex()) {
            assertEquals(source[i * 2], frame.sourcePtsUs)
            assertEquals(i * 100_000L, frame.outputTick)
            assertEquals(i * 800L, frame.outputTick / V1OutputClock.SAMPLE_TICKS)
        }
        assertEquals(96_000L, V1OutputClock.audioFrameCount(schedule.durationTicks))
    }

    @Test fun irregularPtsAndOffGridCutShareOneOutputClockWithoutReadingOutsideTheClip() {
        val source = longArrayOf(0, 7_200, 11_801, 20_003, 29_002, 49_000, 109_008, 115_000, 147_890)
        val spans = listOf(
            MontageSpan(11_801 * 6L, 49_000 * 6L, emptyList()),
            MontageSpan(109_008 * 6L, 155_000 * 6L, emptyList())
        )
        val schedule = V1FrameSchedule(source, spans, 155_000)
        val frames = schedule.frames().toList()
        assertEquals(listOf(11_801L, 20_003L, 29_002L, 115_000L, 115_000L), frames.map { it.sourcePtsUs })
        assertEquals(listOf(0, 0, 0, 1, 1), frames.map { it.clipIndex })
        assertEquals(listOf(0L, 100_000L, 200_000L, 300_000L, 400_000L), frames.map { it.outputTick })
        assertEquals(3_994L, V1OutputClock.audioFrameCount(schedule.durationTicks))
    }

    @Test fun failsWhenRequestedEndpointsAreNotNativePresentations() {
        val source = longArrayOf(0, 8_334, 16_667)
        assertThrows(IllegalArgumentException::class.java) {
            V1FrameSchedule(source, listOf(MontageSpan(6L,16_667 * 6L, emptyList())), 24_999)
        }
        assertThrows(IllegalArgumentException::class.java) {
            V1FrameSchedule(source, listOf(MontageSpan(0, 100_001L, emptyList())), 24_999)
        }
        assertThrows(IllegalArgumentException::class.java) {
            V1FrameSchedule(longArrayOf(0, 8_334, 8_334), listOf(MontageSpan(0, 24_999 * 6L, emptyList())), 24_999)
        }
    }

    @Test fun longClockNeverAccumulatesRoundingDrift() {
        val frames = V1OutputClock.frameCount(V1OutputClock.usToTicks(720_000_000))
        assertEquals(43_200L, frames)
        assertEquals(719_983_333L, V1OutputClock.videoPtsUs(frames - 1))
        assertEquals(720_000_000L, V1OutputClock.videoPtsUs(frames))
        assertEquals(34_560_000L, V1OutputClock.audioFrameCount(V1OutputClock.usToTicks(720_000_000)))
    }

    @Test fun cadenceRejectsNearSixtyAverageWithLocalJitter() {
        val duration = 2_000_000L
        val stamps = LongArray(120) { V1OutputClock.videoPtsUs(it.toLong()) + if (it == 38) 1_000L else 0L }
        val legacy = OutputPacing()
        stamps.forEach(legacy::accept)
        assertEquals(60.0, legacy.verify(60, null, duration), .01)
        val strict = V1EncodedCadence(duration)
        val ordered = OutputPacing(strict::accept)
        val error = assertThrows(IllegalArgumentException::class.java) { stamps.forEach(ordered::accept) }
        assertTrue(error.message.orEmpty().contains("frame 38"))
    }

    @Test fun exactCadenceAcceptsSmallContainerRoundingButRejectsMissingOrExtraFrames() {
        val duration = 2_000_000L
        val strict = V1EncodedCadence(duration)
        val reorder = OutputPacing(strict::accept)
        val stamps = LongArray(120) { V1OutputClock.videoPtsUs(it.toLong()) + if (it % 3 == 2) 1L else 0L }
        for (i in stamps.indices step 2) {
            reorder.accept(stamps[i + 1])
            reorder.accept(stamps[i])
        }
        reorder.finish()
        strict.finish()
        assertThrows(IllegalArgumentException::class.java) { strict.accept(2_000_000) }
        val short = V1EncodedCadence(duration)
        stamps.dropLast(1).forEach(short::accept)
        assertThrows(IllegalArgumentException::class.java) { short.finish() }
    }

    @Test fun cancellationPublishesOneReasonAndEachListenerExactlyOnce() {
        repeat(30) {
            val token = ExportCancellationToken("export")
            val ready = CountDownLatch(1)
            val invocations = AtomicInteger()
            val register = thread {
                ready.await()
                token.addOnCancelListener { if (it == token.reason) invocations.incrementAndGet() }
            }
            val cancel = thread {
                ready.await()
                token.cancel(ExportCancelReason.SYSTEM_FGS_TIMEOUT)
            }
            ready.countDown()
            register.join()
            cancel.join()
            assertTrue(token.isCancelled)
            assertEquals(1, invocations.get())
            assertFalse(token.cancel(ExportCancelReason.LOW_MEMORY))
            assertEquals(ExportCancelReason.SYSTEM_FGS_TIMEOUT, token.reason)
        }
    }

    @Test fun unregisteringOneOfTwoIdenticalListenersRetainsTheOther() {
        val token = ExportCancellationToken("export")
        var count = 0
        val listener: (ExportCancelReason) -> Unit = { count++ }
        val unregister = token.addOnCancelListener(listener)
        token.addOnCancelListener(listener)
        unregister()
        token.cancel()
        assertEquals(1, count)
    }

    @Test fun historySurvivesReopenAndRetriesDoNotDoubleCount() = historyTest { root ->
        val store = CreativeHistoryStore({ root })
        val first = event(1)
        assertTrue(store.append(first))
        assertFalse(store.append(first))
        try {
            store.append(first.copy(recipeId = "different"))
            fail("Conflicting entries must be rejected")
        } catch (_: IllegalArgumentException) { }
        val reopened = CreativeHistoryStore({ root })
        assertEquals(listOf(first), reopened.recent("elt/1", 20))
        assertTrue(reopened.recent("elt/2", 20).isEmpty())
        assertEquals(1, reopened.removeProject(first.projectId))
        assertTrue(store.recent("elt/1", 20).isEmpty())
    }

    @Test fun concurrentHistoryWritersAreSerializedAndKeepBothLanes() = historyTest { root ->
        val store = CreativeHistoryStore({ root })
        val entries = (1..24).map { event(it) }
        val inserted = entries.flatMap { entry -> listOf(async { store.append(entry) }, async { store.append(entry) }) }
            .awaitAll()
        assertEquals(24, inserted.count { it })
        assertEquals(entries.toSet(), store.recent("elt/1", 512).toSet())
        assertEquals(12, store.recent("elt/1", 512).count { it.lane == CreativeLane.VARIATION })
    }

    @Test fun malformedHistoryCannotBeSilentlyReset() = historyTest { root ->
        val file = File(root, "creative-history.json")
        val original = """{"version":65535,"entries":[]}"""
        file.writeText(original)
        val store = CreativeHistoryStore({ root })
        try {
            store.append(event(1))
            fail("An unsupported version cannot be overwritten")
        } catch (_: IllegalArgumentException) { }
        assertEquals(original, file.readText())
    }

    private fun historyTest(block: suspend kotlinx.coroutines.CoroutineScope.(File) -> Unit) {
        val directory = Files.createTempDirectory("ghost-v1-history-test").toFile()
        try { runBlocking { block(directory) } } finally { directory.deleteRecursively() }
    }

    private fun event(sequence: Int) = CreativeHistoryEntry(
        operationId = "operation-$sequence", projectId = "project", committedRevision = sequence.toLong(),
        policyVersion = "elt/1", recipeId = "recipe-$sequence",
        lane = if (sequence % 2 == 0) CreativeLane.VARIATION else CreativeLane.ESTABLISHED, committedAtMs = 10_000L
    )
}
