package com.vyomyn.ai.ghost.v1

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal enum class CreativeLane { ESTABLISHED, VARIATION }

private val historyId = Regex("[A-Za-z0-9][A-Za-z0-9._:/-]{0,95}")

@Serializable
internal data class CreativeHistoryEntry(
    val operationId: String,
    val projectId: String,
    val committedRevision: Long,
    val policyVersion: String,
    val recipeId: String,
    val lane: CreativeLane,
    val committedAtMs: Long
) {
    init {
        require(listOf(operationId, projectId, policyVersion, recipeId).all { it.matches(historyId) })
        require(committedRevision > 0 && committedAtMs >= 0)
    }
}

/** App-private decision history. Call after the edited revision is committed, with a stable operation ID. */
internal class CreativeHistoryStore(
    private val directory: () -> File,
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    @Serializable
    private data class Snapshot(val version: Int, val entries: List<CreativeHistoryEntry>)

    private val mutex = Mutex()
    private val json = Json
    private val capacity = 512
    private val maximumBytes = 384L * 1024
    private val fileName = "creative-history.json"

    suspend fun append(entry: CreativeHistoryEntry): Boolean = locked {
        val file = File(directory(), fileName)
        val entries = read(file)
        entries.firstOrNull { it.operationId == entry.operationId }?.let {
            require(it == entry) { "Creative operation ID already describes another committed edit" }
            return@locked false
        }
        write(file, (entries + entry).takeLast(capacity))
        true
    }

    /** Call only after the matching edited revision is committed. Reuses the existing atomic
     * store and stable operation ID; requested or incomplete effects never earn variation.
     */
    suspend fun appendRenderedVariation(entry: CreativeHistoryEntry,
        evidence: V1RenderedVariationVerifier.Evidence): Boolean {
        require(entry.lane == CreativeLane.VARIATION && evidence.qualifies &&
            entry.operationId == evidence.operationId)
        return append(entry)
    }

    suspend fun findOperation(operationId: String): CreativeHistoryEntry? = locked {
        require(operationId.matches(historyId))
        read(File(directory(),fileName)).firstOrNull { it.operationId == operationId }
    }

    suspend fun recent(policyVersion: String, limit: Int): List<CreativeHistoryEntry> = locked {
        require(policyVersion.matches(historyId) && limit in 1..capacity)
        read(File(directory(), fileName)).asReversed().filter { it.policyVersion == policyVersion }.take(limit)
    }

    suspend fun removeProject(projectId: String): Int = locked {
        require(projectId.matches(historyId))
        val file = File(directory(), fileName)
        val existing = read(file)
        val retained = existing.filterNot { it.projectId == projectId }
        val removed = existing.size - retained.size
        if (removed > 0) write(file, retained)
        removed
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    private fun read(file: File): List<CreativeHistoryEntry> {
        if (!file.exists()) return emptyList()
        require(file.isFile && file.length() in 1..maximumBytes) { "Invalid creative history size" }
        val snapshot = json.decodeFromString(Snapshot.serializer(), file.readText())
        require(snapshot.version == 1 && snapshot.entries.size <= capacity &&
            snapshot.entries.map { it.operationId }.distinct().size == snapshot.entries.size) {
            "Unsupported or inconsistent creative history"
        }
        return snapshot.entries
    }

    private fun write(file: File, entries: List<CreativeHistoryEntry>) {
        val parent = requireNotNull(file.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Cannot open local creative history storage" }
        val bytes = json.encodeToString(Snapshot.serializer(), Snapshot(1, entries)).encodeToByteArray()
        require(bytes.size <= maximumBytes)
        val staging = File(parent, "creative-history.pending")
        try {
            staging.outputStream().use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staging.delete()
        }
    }
}
