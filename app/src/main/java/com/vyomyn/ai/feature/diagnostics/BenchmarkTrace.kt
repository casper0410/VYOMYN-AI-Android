package com.vyomyn.ai.feature.diagnostics

import com.vyomyn.ai.BuildConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** Run-scoped observational counters. No media, prompts or user content are stored here. */
internal object BenchmarkTrace {
    private data class Entry(val count: AtomicLong, val detail: String)
    @Volatile private var active = false
    private val entries = ConcurrentHashMap<String, Entry>()
    fun begin() { entries.clear(); active = BuildConfig.DEBUG && BuildConfig.DEVICE_DIAGNOSTICS }
    fun hit(name: String, detail: String = "") {
        if (!active) return
        entries.computeIfAbsent(name) { Entry(AtomicLong(), detail) }.count.incrementAndGet()
    }
    fun drain(): JSONObject {
        val out = JSONObject()
        entries.keys.toList().sorted().forEach { key ->
            entries.remove(key)?.let { entry ->
                out.put(key, JSONObject().put("count", entry.count.get()).put("firstDetail", entry.detail))
            }
        }
        return out
    }
    fun end() { active = false; entries.clear() }
}
