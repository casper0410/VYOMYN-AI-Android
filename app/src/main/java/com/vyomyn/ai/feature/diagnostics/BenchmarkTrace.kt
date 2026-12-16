package com.vyomyn.ai.feature.diagnostics

import com.vyomyn.ai.BuildConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import org.json.JSONArray

/** Run-scoped counters and bounded, opt-in diagnostics saved only in the local report. */
internal object BenchmarkTrace {
    private data class Entry(val count: AtomicLong, val detail: String)
    @Volatile private var active = false
    private val entries = ConcurrentHashMap<String, Entry>()
    private val details = ArrayList<JSONObject>()
    val enabled get() = active
    @Synchronized fun begin() { entries.clear(); details.clear(); active = BuildConfig.DEBUG && BuildConfig.DEVICE_DIAGNOSTICS }
    fun hit(name: String, detail: String = "") {
        if (!active) return
        entries.computeIfAbsent(name) { Entry(AtomicLong(), detail) }.count.incrementAndGet()
    }
    @Synchronized fun detail(name: String, payload: JSONObject) {
        if (active && details.size < 2048) details.add(JSONObject().put("stage", name).put("data", payload))
    }
    @Synchronized fun drain(): JSONObject {
        val out = JSONObject()
        entries.keys.toList().sorted().forEach { key ->
            entries.remove(key)?.let { entry ->
                out.put(key, JSONObject().put("count", entry.count.get()).put("firstDetail", entry.detail))
            }
        }
        if (details.isNotEmpty()) {
            out.put("details", JSONArray(details.toList()))
            details.clear()
        }
        return out
    }
    @Synchronized fun end() { active = false; entries.clear(); details.clear() }
}
