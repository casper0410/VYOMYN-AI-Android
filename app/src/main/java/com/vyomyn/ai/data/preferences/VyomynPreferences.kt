package com.vyomyn.ai.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vyomyn.ai.domain.model.AspectRatio
import com.vyomyn.ai.domain.model.BitratePreset
import com.vyomyn.ai.domain.model.ExportCodec
import com.vyomyn.ai.domain.model.ExportResolution
import com.vyomyn.ai.domain.model.ExportSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vyomynDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vyomyn_ai_preferences"
)

/**
 * Local user preferences. Strictly contains NO performance-mode toggles or third-party AI settings.
 */
data class UserPreferences(
    val defaultAspectRatio: AspectRatio = AspectRatio.RATIO_16_9,
    val snapToTimelineEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val autosaveEnabled: Boolean = true,
    val defaultExportResolution: ExportResolution = ExportResolution.FHD_1080,
    val defaultExportFps: Int = 60,
    val defaultExportBitrate: BitratePreset = BitratePreset.HIGH,
    val defaultExportCodec: ExportCodec = ExportCodec.H264,
    val exportProgressNotifications: Boolean = true,
    val exportCompleteNotifications: Boolean = true
) {
    fun toDefaultExportSettings(): ExportSettings = ExportSettings(
        aspectRatio = defaultAspectRatio,
        resolution = defaultExportResolution,
        frameRate = defaultExportFps,
        bitratePreset = defaultExportBitrate,
        codec = defaultExportCodec,
        preferHardwareAcceleration = true
    )
}

class VyomynPreferencesRepository(private val context: Context) {

    private object Keys {
        val DEFAULT_ASPECT_RATIO = stringPreferencesKey("default_aspect_ratio")
        val SNAP_TO_TIMELINE = booleanPreferencesKey("snap_to_timeline")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val AUTOSAVE_ENABLED = booleanPreferencesKey("autosave_enabled")
        val EXPORT_RESOLUTION = stringPreferencesKey("export_resolution")
        val EXPORT_FPS = intPreferencesKey("export_fps")
        val EXPORT_BITRATE = stringPreferencesKey("export_bitrate")
        val EXPORT_CODEC = stringPreferencesKey("export_codec")
        val NOTIFY_EXPORT_PROGRESS = booleanPreferencesKey("notify_export_progress")
        val NOTIFY_EXPORT_COMPLETE = booleanPreferencesKey("notify_export_complete")
    }

    val preferences: Flow<UserPreferences> = context.vyomynDataStore.data.map { prefs ->
        UserPreferences(
            defaultAspectRatio = prefs[Keys.DEFAULT_ASPECT_RATIO]
                ?.let { runCatching { AspectRatio.valueOf(it) }.getOrNull() }
                ?: AspectRatio.RATIO_16_9,
            snapToTimelineEnabled = prefs[Keys.SNAP_TO_TIMELINE] ?: true,
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            autosaveEnabled = prefs[Keys.AUTOSAVE_ENABLED] ?: true,
            defaultExportResolution = prefs[Keys.EXPORT_RESOLUTION]
                ?.let { runCatching { ExportResolution.valueOf(it) }.getOrNull() }
                ?: ExportResolution.FHD_1080,
            defaultExportFps = prefs[Keys.EXPORT_FPS] ?: 60,
            defaultExportBitrate = prefs[Keys.EXPORT_BITRATE]
                ?.let { runCatching { BitratePreset.valueOf(it) }.getOrNull() }
                ?: BitratePreset.HIGH,
            defaultExportCodec = prefs[Keys.EXPORT_CODEC]
                ?.let { runCatching { ExportCodec.valueOf(it) }.getOrNull() }
                ?: ExportCodec.H264,
            exportProgressNotifications = prefs[Keys.NOTIFY_EXPORT_PROGRESS] ?: true,
            exportCompleteNotifications = prefs[Keys.NOTIFY_EXPORT_COMPLETE] ?: true
        )
    }

    suspend fun updateDefaultAspectRatio(ratio: AspectRatio) {
        context.vyomynDataStore.edit { it[Keys.DEFAULT_ASPECT_RATIO] = ratio.name }
    }

    suspend fun setSnapToTimeline(enabled: Boolean) {
        context.vyomynDataStore.edit { it[Keys.SNAP_TO_TIMELINE] = enabled }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        context.vyomynDataStore.edit { it[Keys.HAPTICS_ENABLED] = enabled }
    }

    suspend fun setAutosaveEnabled(enabled: Boolean) {
        context.vyomynDataStore.edit { it[Keys.AUTOSAVE_ENABLED] = enabled }
    }

    suspend fun updateExportDefaults(
        resolution: ExportResolution? = null,
        fps: Int? = null,
        bitrate: BitratePreset? = null,
        codec: ExportCodec? = null
    ) {
        context.vyomynDataStore.edit { prefs ->
            resolution?.let { prefs[Keys.EXPORT_RESOLUTION] = it.name }
            fps?.let { prefs[Keys.EXPORT_FPS] = it }
            bitrate?.let { prefs[Keys.EXPORT_BITRATE] = it.name }
            codec?.let { prefs[Keys.EXPORT_CODEC] = it.name }
        }
    }

    suspend fun updateNotifications(progress: Boolean? = null, complete: Boolean? = null) {
        context.vyomynDataStore.edit { prefs ->
            progress?.let { prefs[Keys.NOTIFY_EXPORT_PROGRESS] = it }
            complete?.let { prefs[Keys.NOTIFY_EXPORT_COMPLETE] = it }
        }
    }
}
