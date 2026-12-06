package io.glimpse.core.database

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.glimpse.core.model.GifExportFormat
import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.QualityMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import okio.Path.Companion.toPath
import java.io.File

/**
 * 基于 Jetpack DataStore Preferences KMP 的跨平台设置持久化实现。
 */
class DataStoreSettingsRepository(
    preferencesFilePath: String,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
) : SettingsRepository, AutoCloseable {
    private val dataStore: DataStore<Preferences> = run {
        File(preferencesFilePath).parentFile?.mkdirs()
        PreferenceDataStoreFactory.createWithPath(
            scope = scope,
            produceFile = { preferencesFilePath.toPath() }
        )
    }

    override fun close() {
        scope.cancel()
    }

    override val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            qualityMode = prefs[KEY_QUALITY_MODE]?.let { runCatching { QualityMode.valueOf(it) }.getOrNull() }
                ?: QualityMode.ABSOLUTE_BEST,
            livePhotoExportMode = prefs[KEY_LIVE_EXPORT_MODE]?.let {
                runCatching { LivePhotoExportMode.valueOf(it) }.getOrNull()
            } ?: LivePhotoExportMode.MOTION_PHOTO_JPG,
            gifExportFormat = prefs[KEY_GIF_EXPORT_FORMAT]?.let {
                runCatching { GifExportFormat.valueOf(it) }.getOrNull()
            } ?: GifExportFormat.GIF,
            useMvimgPrefix = prefs[KEY_USE_MVIMG_PREFIX] ?: true,
            maxConcurrency = (prefs[KEY_MAX_CONCURRENCY] ?: 3).coerceIn(1, 6),
            customSaveDir = prefs[KEY_CUSTOM_SAVE_DIR] ?: "",
            namingTemplate = prefs[KEY_NAMING_TEMPLATE] ?: "{author}/{postId}_{index}",
            ffmpegPath = prefs[KEY_FFMPEG_PATH] ?: "",
            navigationRailExpanded = prefs[KEY_NAV_RAIL_EXPANDED] ?: true,
            themeMode = prefs[KEY_THEME_MODE] ?: "SYSTEM",
            themePreset = prefs[KEY_THEME_PRESET] ?: "GLIMPSE_BLUE",
            themeCustomColorArgb = prefs[KEY_THEME_CUSTOM_COLOR] ?: 0xFF3482FFL,
            themePaletteStyle = prefs[KEY_THEME_PALETTE_STYLE] ?: "TONAL_SPOT"
        )
    }

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { prefs ->
            val current = AppSettings(
                qualityMode = prefs[KEY_QUALITY_MODE]?.let { runCatching { QualityMode.valueOf(it) }.getOrNull() }
                    ?: QualityMode.ABSOLUTE_BEST,
                livePhotoExportMode = prefs[KEY_LIVE_EXPORT_MODE]?.let {
                    runCatching { LivePhotoExportMode.valueOf(it) }.getOrNull()
                } ?: LivePhotoExportMode.MOTION_PHOTO_JPG,
                gifExportFormat = prefs[KEY_GIF_EXPORT_FORMAT]?.let {
                    runCatching { GifExportFormat.valueOf(it) }.getOrNull()
                } ?: GifExportFormat.GIF,
                useMvimgPrefix = prefs[KEY_USE_MVIMG_PREFIX] ?: true,
                maxConcurrency = (prefs[KEY_MAX_CONCURRENCY] ?: 3).coerceIn(1, 6),
                customSaveDir = prefs[KEY_CUSTOM_SAVE_DIR] ?: "",
                namingTemplate = prefs[KEY_NAMING_TEMPLATE] ?: "{author}/{postId}_{index}",
                ffmpegPath = prefs[KEY_FFMPEG_PATH] ?: "",
                navigationRailExpanded = prefs[KEY_NAV_RAIL_EXPANDED] ?: true,
                themeMode = prefs[KEY_THEME_MODE] ?: "SYSTEM",
                themePreset = prefs[KEY_THEME_PRESET] ?: "GLIMPSE_BLUE",
                themeCustomColorArgb = prefs[KEY_THEME_CUSTOM_COLOR] ?: 0xFF3482FFL,
                themePaletteStyle = prefs[KEY_THEME_PALETTE_STYLE] ?: "TONAL_SPOT"
            )
            val updated = transform(current)
            prefs[KEY_QUALITY_MODE] = updated.qualityMode.name
            prefs[KEY_LIVE_EXPORT_MODE] = updated.livePhotoExportMode.name
            prefs[KEY_GIF_EXPORT_FORMAT] = updated.gifExportFormat.name
            prefs[KEY_USE_MVIMG_PREFIX] = updated.useMvimgPrefix
            prefs[KEY_MAX_CONCURRENCY] = updated.maxConcurrency.coerceIn(1, 6)
            prefs[KEY_CUSTOM_SAVE_DIR] = updated.customSaveDir
            prefs[KEY_NAMING_TEMPLATE] = updated.namingTemplate
            prefs[KEY_FFMPEG_PATH] = updated.ffmpegPath
            prefs[KEY_NAV_RAIL_EXPANDED] = updated.navigationRailExpanded
            prefs[KEY_THEME_MODE] = updated.themeMode
            prefs[KEY_THEME_PRESET] = updated.themePreset
            prefs[KEY_THEME_CUSTOM_COLOR] = updated.themeCustomColorArgb
            prefs[KEY_THEME_PALETTE_STYLE] = updated.themePaletteStyle
        }
    }

    private companion object {
        val KEY_QUALITY_MODE = stringPreferencesKey("quality_mode")
        val KEY_LIVE_EXPORT_MODE = stringPreferencesKey("live_export_mode")
        val KEY_GIF_EXPORT_FORMAT = stringPreferencesKey("gif_export_format")
        val KEY_USE_MVIMG_PREFIX = booleanPreferencesKey("use_mvimg_prefix")
        val KEY_MAX_CONCURRENCY = intPreferencesKey("max_concurrency")
        val KEY_CUSTOM_SAVE_DIR = stringPreferencesKey("custom_save_dir")
        val KEY_NAMING_TEMPLATE = stringPreferencesKey("naming_template")
        val KEY_FFMPEG_PATH = stringPreferencesKey("ffmpeg_path")
        val KEY_NAV_RAIL_EXPANDED = booleanPreferencesKey("navigation_rail_expanded")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_THEME_PRESET = stringPreferencesKey("theme_preset")
        val KEY_THEME_CUSTOM_COLOR = longPreferencesKey("theme_custom_color_argb")
        val KEY_THEME_PALETTE_STYLE = stringPreferencesKey("theme_palette_style")
    }
}
