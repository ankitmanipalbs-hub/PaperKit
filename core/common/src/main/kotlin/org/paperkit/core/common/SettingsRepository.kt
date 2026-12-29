package org.paperkit.core.common

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

data class PaperKitSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val defaultDpi: Int = 300,
    val stripExifByDefault: Boolean = true,
)

class SettingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<PaperKitSettings> = _settings.asStateFlow()

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _settings.update { it.copy(themeMode = mode) }
    }

    fun setDefaultDpi(dpi: Int) {
        val clamped = dpi.coerceIn(MIN_DPI, MAX_DPI)
        prefs.edit().putInt(KEY_DEFAULT_DPI, clamped).apply()
        _settings.update { it.copy(defaultDpi = clamped) }
    }

    fun setStripExifByDefault(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STRIP_EXIF, enabled).apply()
        _settings.update { it.copy(stripExifByDefault = enabled) }
    }

    private fun load(): PaperKitSettings {
        val themeName = runCatching { prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name) }
            .getOrNull()
        val theme = runCatching { ThemeMode.valueOf(themeName ?: ThemeMode.SYSTEM.name) }
            .getOrDefault(ThemeMode.SYSTEM)
        val dpi = try {
            prefs.getInt(KEY_DEFAULT_DPI, DEFAULT_DPI)
        } catch (_: ClassCastException) {
            DEFAULT_DPI
        }.coerceIn(MIN_DPI, MAX_DPI)
        val stripExif = try {
            prefs.getBoolean(KEY_STRIP_EXIF, true)
        } catch (_: ClassCastException) {
            true
        }
        return PaperKitSettings(
            themeMode = theme,
            defaultDpi = dpi,
            stripExifByDefault = stripExif,
        )
    }

    companion object {
        private const val PREFS_NAME = "paperkit_settings"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DEFAULT_DPI = "default_dpi"
        private const val KEY_STRIP_EXIF = "strip_exif"
        private const val DEFAULT_DPI = 300
        private const val MIN_DPI = 72
        private const val MAX_DPI = 600
    }
}
