package com.vyomyn.ai.ghost.v1

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class V1RenderedVariationTest {
    private val hash = "a".repeat(64)
    private val plan = V1EditPlanner.reference(listOf(
        V1KillAnchor("a", 18_000_000), V1KillAnchor("b", 24_000_000),
        V1KillAnchor("c", 72_000_000), V1KillAnchor("d", 120_000_000)
    ), 150_000_000, V1MatchMode.SND)
    private val schedule = V1FrameSchedule(LongArray(2500) { it * 10_000L }, plan.spans, 25_000_000)
    private val protected = plan.groups.flatMap { group -> group.killFrames.map { (it-10)..(it+10) } }
    private val first = plan.groups[0].startFrame
    private val second = plan.groups[1].startFrame
    private val blur = ((first+30..first+41) + (second+30..second+41)).toSet()
    private val original = byteArrayOf(50, 100, 120)
    private val different = byteArrayOf(60, 100, 120)

    private fun verifier(id: String = "op-1", frames: Set<Long> = blur, ending: Boolean = false) =
        V1RenderedVariationVerifier(id, hash, plan, schedule, protected, frames, ending)

    private fun compare(v: V1RenderedVariationVerifier, changed: Set<Long>): V1RenderedVariationVerifier.Evidence {
        schedule.frames().forEach { frame ->
            v.observe(frame, frame, original, if (frame.index in changed) different else original)
        }
        return v.finish()
    }

    @Test fun actualPixelsNotRequestedEffectsDetermineVariation() {
        val measured = compare(verifier(), blur)
        assertEquals(24L, measured.changedFrames)
        assertEquals(setOf(plan.groups[0].id, plan.groups[1].id), measured.changedGroups)
        assertTrue(measured.qualifies)
        assertFalse(compare(verifier(), emptySet()).qualifies)
        assertFalse(compare(verifier(), blur.take(17).toSet()).qualifies)
        assertFalse(compare(verifier(), blur.filter { it < plan.groups[0].endFrame }.toSet()).qualifies)
        val tail = (plan.frames-17 until plan.frames).toSet()
        val fadeOnly = compare(verifier(frames = emptySet(), ending = true), tail)
        assertTrue(fadeOnly.actualEndingDifference)
        assertEquals(17L, fadeOnly.changedFrames)
        assertFalse(fadeOnly.qualifies)
        val mix = compare(verifier(ending = true), tail + blur.first())
        assertTrue(mix.qualifies)
    }

    @Test fun rejectsProtectedOrUnscheduledChangesAndIncompleteEvidence() {
        val v = verifier()
        assertTrue(runCatching { v.finish() }.isFailure)
        val frame = schedule.frames().first()
        assertTrue(runCatching { v.observe(frame, frame.copy(sourcePtsUs = frame.sourcePtsUs+1), original, different) }.isFailure)
        assertTrue(runCatching { v.finish() }.isFailure)
        val unsafe = verifier()
        val kill = plan.groups.first().killFrames.first()
        assertTrue(runCatching {
            schedule.frames().takeWhile { it.index <= kill }.forEach {
                unsafe.observe(it, it, original, if (it.index == kill) different else original)
            }
        }.isFailure)
        assertTrue(runCatching { unsafe.finish() }.isFailure)
        assertTrue(runCatching { verifier(frames = setOf(kill+27)) }.isFailure)
        val cut = plan.groups.first().endFrame
        assertTrue(runCatching { verifier(frames = setOf(cut-24)) }.isFailure)
        val stray = verifier()
        assertTrue(runCatching { stray.observe(frame, frame, original, different) }.isFailure)
    }

    @Test fun onlyMeasuredVariationPersistsAndStableOperationDoesNotDoubleCount() = runBlocking {
        val directory = Files.createTempDirectory("ghost-rendered-history").toFile()
        try {
            val store = CreativeHistoryStore({ directory })
            val entry = CreativeHistoryEntry("op-1", "project", 1, "elt/1", "recipe",
                CreativeLane.VARIATION, 100)
            val insufficient = compare(verifier(), emptySet())
            assertTrue(runCatching { store.appendRenderedVariation(entry, insufficient) }.isFailure)
            assertTrue(store.recent("elt/1", 100).isEmpty())
            val proof = compare(verifier(), blur)
            assertTrue(store.appendRenderedVariation(entry, proof))
            val reopened = CreativeHistoryStore({ directory })
            assertFalse(reopened.appendRenderedVariation(entry, proof))
            assertEquals(listOf(entry), reopened.recent("elt/1", 100))
            assertTrue(runCatching { reopened.appendRenderedVariation(entry.copy(operationId = "other"), proof) }.isFailure)
        } finally { directory.deleteRecursively() }
    }
}
