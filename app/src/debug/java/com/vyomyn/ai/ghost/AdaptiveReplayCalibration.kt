package com.vyomyn.ai.ghost

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.vyomyn.ai.core.performance.ResourcePolicyManager
import com.vyomyn.ai.domain.model.MediaAssetKind
import com.vyomyn.ai.domain.model.MediaAssetRef
import com.vyomyn.ai.ghost.api.HudRegion
import com.vyomyn.ai.ghost.api.ReplayCalibration
import com.vyomyn.ai.ghost.api.ReplayHudProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

private const val SAMPLE_US = 150_000L
private const val WINDOW_US = 900_000L

/** Count corroborated reads without treating absent HUD as a contrary vote. */
internal fun support(reads: List<Int?>): Int {
    val visible = reads.filterNotNull()
    if (visible.size < 3 || visible.size * 2 < reads.size) return 0
    if (visible.zipWithNext().any { (a, b) -> b - a !in 0..2 }) return 0
    return if (reads.zipWithNext().any { (a, b) -> a != null && a == b }) visible.size else 0
}

internal fun chooseProfile(windows: Map<ReplayHudProfile, List<Int>>): ReplayHudProfile? =
    windows.entries.filter { (_, votes) -> votes.count { it > 0 } >= 2 }
        .maxWithOrNull(compareBy<Map.Entry<ReplayHudProfile, List<Int>>>(
            { it.value.count { score -> score > 0 } }, { it.value.sum() }, { -it.key.slot }
        ))?.key

internal class ReplayProfileStore(context: Context) {
    private val preferences = context.getSharedPreferences("ghost_replay_calibration_v1", Context.MODE_PRIVATE)
    fun read(): List<ReplayHudProfile> = (1..2).mapNotNull { slot ->
        val value = preferences.getString("placement_$slot", null) ?: return@mapNotNull null
        runCatching { ReplayHudProfile(slot, Json.decodeFromString<HudRegion>(value)) }.getOrNull()
    }

    fun save(profile: ReplayHudProfile) {
        check(preferences.edit().putString("placement_${profile.slot}", Json.encodeToString(profile.counter)).commit())
    }

    fun clear() { check(preferences.edit().clear().commit()) }
}

internal class AdaptiveReplayCalibration(
    private val context: Context, private val policy: ResourcePolicyManager
) : ReplayCalibration {
    private val store = ReplayProfileStore(context)
    private val edits = Mutex()

    override suspend fun profiles() = withContext(Dispatchers.IO) { edits.withLock { store.read() } }
    override suspend fun reset() = withContext(Dispatchers.IO) { edits.withLock { store.clear() } }

    private suspend fun <T> useMedia(asset: MediaAssetRef, block: (checkpoint: () -> Unit) -> T): T =
        withContext(Dispatchers.IO) {
            require(asset.kind == MediaAssetKind.VIDEO && !asset.isMissing && asset.durationUs > 0)
            require(asset.managedCopyPath != null || Uri.parse(asset.uriString).scheme == "content")
            val job = coroutineContext
            check(!policy.exportPending && policy.mediaStage.tryLock()) { "Wait for media processing to finish." }
            try {
                val check = {
                    job.ensureActive()
                    check(!policy.exportPending && !policy.policy.value.shouldInterruptHeavyBackgroundWork) {
                        "Calibration paused for device protection or export."
                    }
                }
                check()
                block(check)
            } finally {
                policy.mediaStage.unlock()
            }
        }

    override suspend fun preview(asset: MediaAssetRef, timeUs: Long): Bitmap? =
        useMedia(asset) {
            MediaMetadataRetriever().use { reader ->
                if (asset.managedCopyPath != null) reader.setDataSource(asset.managedCopyPath)
                else reader.setDataSource(context, Uri.parse(asset.uriString))
                val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                require(width > 0 && height > 0) { "No video preview is available." }
                val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                val sideways = rotation == 90 || rotation == 270
                val displayWidth = if (sideways) height else width
                val displayHeight = if (sideways) width else height
                val scale = (1920.0 / maxOf(displayWidth, displayHeight)).coerceAtMost(1.0)
                reader.getScaledFrameAtTime(timeUs.coerceIn(0, asset.durationUs - 1),
                    MediaMetadataRetriever.OPTION_CLOSEST, (displayWidth * scale).roundToInt().coerceAtLeast(1),
                    (displayHeight * scale).roundToInt().coerceAtLeast(1))
            }
        }

    override suspend fun verify(asset: MediaAssetRef): ReplayHudProfile? = edits.withLock {
        val saved = withContext(Dispatchers.IO) { store.read() }
        if (saved.isEmpty()) return@withLock null
        useMedia(asset) { checkpoint ->
            val end = (asset.durationUs - WINDOW_US).coerceAtLeast(0)
            // Spread short probes over gameplay so an intro or a temporary HUD gap cannot decide the profile.
            val starts = listOf(0L, end / 5, end / 2, end * 4 / 5, end).distinct()
                .fold(mutableListOf<Long>()) { picked, start ->
                    if (picked.isEmpty() || start - picked.last() >= WINDOW_US) picked += start
                    picked
                }
            chooseProfile(probe(asset, saved, starts, checkpoint))
        }
    }

    override suspend fun confirm(asset: MediaAssetRef, timeUs: Long, counter: HudRegion, slot: Int): ReplayHudProfile? =
        edits.withLock {
            val profile = ReplayHudProfile(slot, counter)
            useMedia(asset) { checkpoint ->
                val start = (timeUs - WINDOW_US / 2).coerceIn(0, (asset.durationUs - WINDOW_US).coerceAtLeast(0))
                val valid = probe(asset, listOf(profile), listOf(start), checkpoint).getValue(profile).single() > 0
                if (!valid) return@useMedia null
                checkpoint()
                store.save(profile)
                profile
            }
        }

    private fun probe(
        asset: MediaAssetRef, profiles: List<ReplayHudProfile>, starts: List<Long>, checkpoint: () -> Unit
    ): Map<ReplayHudProfile, List<Int>> {
        val scores = profiles.associateWith { mutableListOf<Int>() }
        val decoder = ReplayDecoder(context, asset, checkpoint)
        val pixels = CounterPixels()
        CounterNet(context.assets).use { model ->
            for (start in starts) {
                val observations = profiles.associateWith { mutableListOf<Int?>() }
                val crops = mutableMapOf<ReplayHudProfile, ReplayCrop?>()
                decoder.decodeCalibration(start, minOf(start + WINDOW_US, asset.durationUs - 1), SAMPLE_US) { _, image, rotation ->
                    for (profile in profiles) {
                        if (!crops.containsKey(profile)) {
                            val rect = image.cropRect
                            crops[profile] = runCatching {
                                ReplayCrop(rect.width(), rect.height(), rotation, profile.counter)
                            }.getOrNull()
                        }
                        val rgb = crops[profile]?.extract(image)
                        val counter = rgb?.takeIf { pixels.ratio(it) > HUD_THRESHOLD }?.let {
                            val (value, layout) = model.infer(it)
                            val heads = if (layout == 0) listOf("length", "centre") else listOf("length", "left", "right")
                            value.takeIf { heads.all { name -> margin(model.logits.getValue(name).single()) >= 1f } }
                        }
                        observations.getValue(profile).add(counter)
                    }
                }
                for (profile in profiles) scores.getValue(profile).add(support(observations.getValue(profile)))
            }
        }
        return scores
    }

    private fun margin(values: FloatArray): Float {
        val ranked = values.sortedDescending()
        return ranked[0] - ranked[1]
    }
}
