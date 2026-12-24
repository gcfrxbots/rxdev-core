package com.keepebble.companion.launchpad

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import com.keepebble.core.launchpad.LaunchpadProtocol
import com.keepebble.core.launchpad.LaunchpadProtocol.LaunchpadSlot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class SavedWatchapp(
    val name: String,
    val uuid: String,
    val iconId: Int = LaunchpadProtocol.ICON_STAR,
    val source: String = SOURCE_WATCH,
    val author: String = "",
    val isWatchface: Boolean = false,
    val lastSeenMs: Long = 0L,
    val iconUrl: String = "",
    val customIconBase64: String? = null,
) {
    companion object {
        const val SOURCE_WATCH = "WATCH"
        const val SOURCE_PBW = "PBW"
        const val SOURCE_STORE = "STORE"
        const val SOURCE_CUSTOM = "CUSTOM"
    }
}

@Serializable
data class LaunchpadSettings(
    val enabled: Boolean = true,
    val themeSource: String = LaunchpadPreferences.THEME_SYSTEM,
    val accentColor8: Int = LaunchpadProtocol.ACCENT_CRIMSON,
    val launchDelayMs: Int = LaunchpadProtocol.LAUNCH_DELAY_DEFAULT_MS,
    val iconSizePct: Int = LaunchpadProtocol.ICON_SIZE_DEFAULT_PCT,
    val bundledIconsVersion: Int = 0,
    val categoryNames: List<String> = LaunchpadProtocol.defaultCategoryNames(),
    val slots: List<LaunchpadSlot> = LaunchpadProtocol.defaultSlots(),
    val savedApps: List<SavedWatchapp> = emptyList(),
)

data class ResolvedWatchTheme(
    val bg: UByte,
    val fg: UByte,
    val accent: UByte,
    val accent2: UByte,
    val mode: UByte,
    val label: String,
    val bgArgb: Int = LaunchpadProtocol.pebbleColor8ToArgb(bg),
    val fgArgb: Int = LaunchpadProtocol.pebbleColor8ToArgb(fg),
) {
    val accentArgb: Int get() = LaunchpadProtocol.pebbleColor8ToArgb(accent)
    val accent2Argb: Int get() = LaunchpadProtocol.pebbleColor8ToArgb(accent2)
}

class LaunchpadPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): LaunchpadSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null) ?: return LaunchpadSettings()
        val decoded = runCatching { json.decodeFromString<LaunchpadSettings>(raw) }
            .getOrDefault(LaunchpadSettings())
        val preset = LaunchpadProtocol.findAccentPreset(decoded.accentColor8)
        return decoded.copy(
            accentColor8 = preset.color8,
            launchDelayMs = LaunchpadProtocol.clampLaunchDelayMs(decoded.launchDelayMs),
            iconSizePct = LaunchpadProtocol.clampIconSizePct(decoded.iconSizePct),
            categoryNames = LaunchpadProtocol.normalizeCategoryNames(decoded.categoryNames),
            slots = LaunchpadProtocol.normalizeSlots(decoded.slots),
        )
    }

    fun update(transform: (LaunchpadSettings) -> LaunchpadSettings): LaunchpadSettings {
        val next = transform(load()).let {
            val preset = LaunchpadProtocol.findAccentPreset(it.accentColor8)
            it.copy(
                accentColor8 = preset.color8,
                launchDelayMs = LaunchpadProtocol.clampLaunchDelayMs(it.launchDelayMs),
                iconSizePct = LaunchpadProtocol.clampIconSizePct(it.iconSizePct),
                categoryNames = LaunchpadProtocol.normalizeCategoryNames(it.categoryNames),
                slots = LaunchpadProtocol.normalizeSlots(it.slots),
            )
        }
        prefs.edit().putString(KEY_SETTINGS_JSON, json.encodeToString(next)).apply()
        return next
    }

    fun upsertSavedApp(app: SavedWatchapp): LaunchpadSettings {
        if (!LaunchpadProtocol.isValidLaunchableUuid(app.uuid)) return load()
        val key = app.uuid.trim().lowercase()
        val incomingName = app.name.trim()
        return update { cur ->
            val existingIdx = cur.savedApps.indexOfFirst { it.uuid.equals(key, ignoreCase = true) }
            val existing = if (existingIdx >= 0) cur.savedApps[existingIdx] else null
            val incomingPlaceholder = incomingName.isBlank() || incomingName.startsWith("App ")
            val existingReal = existing != null && existing.name.isNotBlank() && !existing.name.startsWith("App ")
            val resolvedName = when {
                !incomingPlaceholder -> incomingName
                existingReal -> existing.name
                incomingName.isNotBlank() -> incomingName
                else -> "App ${key.take(8)}"
            }
            val resolvedSource = when {
                existing?.source == SavedWatchapp.SOURCE_WATCH && app.source != SavedWatchapp.SOURCE_PBW -> SavedWatchapp.SOURCE_WATCH
                else -> app.source
            }
            val merged = SavedWatchapp(
                name = resolvedName,
                uuid = key,
                iconId = if (existing != null && incomingPlaceholder) {
                    existing.iconId
                } else {
                    app.iconId.coerceIn(0, LaunchpadProtocol.ICON_COUNT - 1)
                },
                source = resolvedSource,
                author = app.author.ifBlank { existing?.author.orEmpty() },
                isWatchface = app.isWatchface || (existing?.isWatchface == true && app.source == SavedWatchapp.SOURCE_CUSTOM),
                lastSeenMs = maxOf(app.lastSeenMs, System.currentTimeMillis()),
                iconUrl = app.iconUrl.ifBlank { existing?.iconUrl.orEmpty() },
                customIconBase64 = app.customIconBase64?.takeIf { it.isNotBlank() } ?: existing?.customIconBase64,
            )
            val rest = cur.savedApps.filterNot { it.uuid.equals(key, ignoreCase = true) }
            cur.copy(savedApps = (listOf(merged) + rest).take(MAX_SAVED_APPS))
        }
    }

    fun removeSavedApp(uuid: String): LaunchpadSettings {
        val key = uuid.trim().lowercase()
        return update { cur ->
            cur.copy(savedApps = cur.savedApps.filterNot { it.uuid.equals(key, ignoreCase = true) })
        }
    }

    companion object {
        const val THEME_SYSTEM = "SYSTEM"
        const val THEME_RXDEV = "RXDEV"
        const val THEME_WATCH_CASE = "WATCH_CASE"
        private const val MAX_SAVED_APPS = 200

        private const val PREFS_NAME = "rxdev_launchpad_prefs"
        private const val KEY_SETTINGS_JSON = "settings_json"

        fun resolveWatchTheme(accentColor8: Int): ResolvedWatchTheme {
            val preset = LaunchpadProtocol.findAccentPreset(accentColor8)
            return ResolvedWatchTheme(
                bg = 0xFFu,
                fg = 0xC0u,
                accent = preset.color8.toUByte(),
                accent2 = preset.secondary8.toUByte(),
                mode = LaunchpadProtocol.THEME_MODE_PHONE,
                label = preset.name,
                bgArgb = 0xFFF7E5CA.toInt(),
                fgArgb = 0xFF0C0910.toInt(),
            )
        }

        fun resolveWatchTheme(context: Context, themeSource: String): ResolvedWatchTheme {
            val prefs = LaunchpadPreferences(context)
            return resolveWatchTheme(prefs.load().accentColor8)
        }
    }
}
