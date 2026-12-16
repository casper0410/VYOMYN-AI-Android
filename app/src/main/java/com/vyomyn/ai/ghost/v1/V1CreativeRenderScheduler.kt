package com.vyomyn.ai.ghost.v1

import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Single-owner orchestration for the qualified blur-only renderer. Scheduling is based on
 * committed actual lanes, not requested lanes. Shipping project transaction/recovery and
 * combined fade/blur integration remain separate gates.
 */
internal class V1CreativeRenderScheduler(private val history: CreativeHistoryStore) {
    internal data class Operation(val operationId: String, val projectId: String,
        val revision: Long, val policyVersion: String, val committedAtMs: Long) {
        fun entry(lane: CreativeLane) = CreativeHistoryEntry(operationId,projectId,revision,
            policyVersion,if(lane==CreativeLane.VARIATION) "rendered-variation" else "rendered-established",
            lane,committedAtMs)
    }
    internal data class Rendered(val file: File, val evidence: V1RenderedVariationVerifier.Evidence)
    internal data class Outcome(val entry: CreativeHistoryEntry, val requested: CreativeLane?,
        val changedFrames: Long?, val replayed: Boolean)
    private val mutex = Mutex()

    suspend fun execute(operation: Operation, sourceSha256: String, timeline: V1EditPlan,
        motion: List<V1MotionEvidence>, blurQualified: Boolean,
        render: suspend (V1CreativeDecision,V1CreativeDecision) -> Rendered,
        commit: suspend (File,CreativeHistoryEntry) -> Unit): Outcome = mutex.withLock {
        require(sourceSha256.matches(sha256Pattern))
        // Validate metadata even before the first render.
        operation.entry(CreativeLane.ESTABLISHED)
        history.findOperation(operation.operationId)?.let { previous ->
            require(previous == operation.entry(previous.lane)) { "Operation ID collision" }
            return@withLock Outcome(previous,null,null,true)
        }
        val recent = history.recent(operation.policyVersion,512)
        val established = V1Creative.choose(timeline,motion,emptyList(),blurQualified,false)
        val candidate = V1Creative.choose(timeline,motion,recent,blurQualified,false)
        suspend fun checked(selected: V1CreativeDecision): Rendered {
            val output = render(established,selected)
            val evidence = output.evidence
            require(output.file.isFile && output.file.length()>0 &&
                evidence.operationId==operation.operationId && evidence.sourceSha256==sourceSha256 &&
                evidence.comparedFrames==timeline.frames &&
                evidence.matchesBlurPair(established.blur,selected.blur)) { "Rendered proof does not match operation/recipe" }
            return output
        }
        var actual = candidate.actual
        var output = checked(candidate)
        if (actual==CreativeLane.VARIATION && !output.evidence.qualifies) {
            // Failed *meaningfulness*, not a failed safety/codec check: discard only the
            // caller-owned staging file and render the established recipe from scratch.
            check(output.file.delete()) { "Cannot discard insufficient variation staging output" }
            actual=CreativeLane.ESTABLISHED
            output=checked(established)
        }
        if(actual==CreativeLane.ESTABLISHED) check(output.evidence.changedFrames==0L) {
            "Established recipe differs from its comparison"
        }
        val entry=operation.entry(actual)
        // The callback must durably publish the matching revision before returning.
        // Crash recovery between publication and history append is not yet integrated with Studio.
        commit(output.file,entry)
        val appended=if(actual==CreativeLane.VARIATION)
            history.appendRenderedVariation(entry,output.evidence) else history.append(entry)
        check(appended) { "Concurrent creative scheduler owner" }
        Outcome(entry,candidate.requested,output.evidence.changedFrames,false)
    }
}
