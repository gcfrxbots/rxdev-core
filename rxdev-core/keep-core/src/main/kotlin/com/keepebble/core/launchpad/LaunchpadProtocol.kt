package com.keepebble.core.launchpad

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Shared AppMessage protocol, preset catalog, binary packing, and Pebble 64-color
 * theme quantization for Launchpad (3 buttons × 3 slots = 9 quick-launch watchapps).
 */
object LaunchpadProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("b27d5143-ae60-4c9d-8f81-4a1d6c0e5004")
    val ZERO_UUID: UUID = UUID(0L, 0L)
    private const val MAX_APPINFO_BYTES = 65_536
    private val appInfoJson = Json { ignoreUnknownKeys = true }

    // AppMessage keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_SLOT_INDEX: UInt = 2u
    const val KEY_SLOTS_PACKED: UInt = 3u
    const val KEY_THEME_BG: UInt = 4u
    const val KEY_THEME_FG: UInt = 5u
    const val KEY_THEME_ACCENT: UInt = 6u
    const val KEY_THEME_ACCENT2: UInt = 7u
    const val KEY_THEME_MODE: UInt = 8u
    const val KEY_LAUNCH_STATUS: UInt = 9u
    const val KEY_TEXT: UInt = 10u
    const val KEY_LAUNCH_DELAY_MS: UInt = 11u

    // Watch -> Phone opcodes
    const val MSG_W2P_INIT: UByte = 1u
    const val MSG_W2P_LAUNCH_SLOT: UByte = 2u

    // Phone -> Watch opcodes
    const val MSG_P2W_CONFIG: UByte = 10u
    const val MSG_P2W_LAUNCH_RESULT: UByte = 11u

    // Theme modes
    const val THEME_MODE_PHONE: UByte = 0u
    const val THEME_MODE_WATCH_CASE: UByte = 1u

    // Launch result codes
    const val LAUNCH_OK: UByte = 0u
    const val LAUNCH_ERR: UByte = 1u

    const val SLOT_COUNT = 9
    const val SLOTS_PER_ROW = 3
    const val MAX_NAME_BYTES = 14
    const val LAUNCH_DELAY_DEFAULT_MS = 500
    const val LAUNCH_DELAY_MIN_MS = 250
    const val LAUNCH_DELAY_MAX_MS = 1500
    const val LAUNCH_DELAY_STEP_MS = 50
    const val LAUNCH_DELAY_MS = LAUNCH_DELAY_DEFAULT_MS

    const val ACCENT_CRIMSON = 0xE0

    data class AccentColorPreset(
        val name: String,
        val color8: Int,
        val argb: Int,
        val secondary8: Int,
    )

    val ACCENT_PRESETS: List<AccentColorPreset> = listOf(
        AccentColorPreset("Crimson", 0xE0, 0xFFAA0000.toInt(), 0xE4),
        AccentColorPreset("Orange", 0xF4, 0xFFFF5500.toInt(), 0xE4),
        AccentColorPreset("Pebble Orange", 0xF8, 0xFFFFAA00.toInt(), 0xF4),
        AccentColorPreset("Sunset Red", 0xF5, 0xFFFF5555.toInt(), 0xE0),
        AccentColorPreset("Bronze", 0xE4, 0xFFAA5500.toInt(), 0xF4),
        AccentColorPreset("Vivid Blue", 0xCB, 0xFF00AAFF.toInt(), 0xC7),
        AccentColorPreset("Cobalt", 0xC7, 0xFF0055FF.toInt(), 0xCB),
        AccentColorPreset("Cyan", 0xCF, 0xFF00FFFF.toInt(), 0xCB),
        AccentColorPreset("Purple", 0xE7, 0xFFAA55FF.toInt(), 0xD3),
        AccentColorPreset("Magenta", 0xF7, 0xFFFF55FF.toInt(), 0xE7),
        AccentColorPreset("Pink", 0xF6, 0xFFFF55AA.toInt(), 0xF5),
        AccentColorPreset("Teal", 0xC9, 0xFF00AA55.toInt(), 0xCE),
    )

    fun clampLaunchDelayMs(ms: Int): Int {
        val clamped = ms.coerceIn(LAUNCH_DELAY_MIN_MS, LAUNCH_DELAY_MAX_MS)
        val steps = Math.round((clamped - LAUNCH_DELAY_MIN_MS).toFloat() / LAUNCH_DELAY_STEP_MS)
        return (LAUNCH_DELAY_MIN_MS + steps * LAUNCH_DELAY_STEP_MS)
            .coerceIn(LAUNCH_DELAY_MIN_MS, LAUNCH_DELAY_MAX_MS)
    }

    fun findAccentPreset(color8: Int): AccentColorPreset {
        val norm = color8 or 0xC0
        return ACCENT_PRESETS.firstOrNull { it.color8 == norm } ?: ACCENT_PRESETS.first()
    }

    // 16 procedural vector icon IDs (0..15)
    const val ICON_ROCKET = 0
    const val ICON_NOTES = 1
    const val ICON_CAMERA = 2
    const val ICON_COMPASS = 3
    const val ICON_MUSIC = 4
    const val ICON_ALARM = 5
    const val ICON_BELL = 6
    const val ICON_GEAR = 7
    const val ICON_SUN = 8
    const val ICON_HEART = 9
    const val ICON_BOLT = 10
    const val ICON_CALENDAR = 11
    const val ICON_CHAT = 12
    const val ICON_WATCH = 13
    const val ICON_MOON = 14
    const val ICON_STAR = 15

    const val ICON_COUNT = 16

    val ICON_LABELS: List<String> = listOf(
        "Rocket",
        "Notes",
        "Camera",
        "Compass",
        "Music",
        "Alarm",
        "Bell",
        "Gear",
        "Sun",
        "Heart",
        "Bolt",
        "Calendar",
        "Chat",
        "Watch",
        "Moon",
        "Star",
    )

    @Serializable
    data class LaunchpadSlot(
        val name: String = "",
        val uuid: String = "",
        val iconId: Int = ICON_ROCKET,
    ) {
        val isConfigured: Boolean
            get() = uuid.isNotBlank() && name.isNotBlank()
    }

    data class LaunchpadPreset(
        val name: String,
        val uuid: String,
        val iconId: Int,
        val category: String,
    )

    val PRESETS: List<LaunchpadPreset> = listOf(
        // RxDev watchapps
        LaunchpadPreset("Clairvoyance", "a16c4032-9d5f-4b8c-9e70-3f0c5b9d4003", ICON_COMPASS, "RxDev"),
        LaunchpadPreset("Keepebble", "8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01", ICON_NOTES, "RxDev"),
        LaunchpadPreset("Shutterbeam", "9d5b3f21-8c4e-4a7b-8d6f-2e9b4a8c3f02", ICON_CAMERA, "RxDev"),
        // System apps (official Core Devices SystemAppIDs.kt)
        LaunchpadPreset("Music", "1f03293d-47af-4f28-b960-f2b02a6dd757", ICON_MUSIC, "System Apps"),
        LaunchpadPreset("Notifications", "b2cae818-10f8-46df-ad2b-98ad2254a3c1", ICON_BELL, "System Apps"),
        LaunchpadPreset("Weather", "61b22bc8-1e29-460d-a236-3fe409a439ff", ICON_SUN, "System Apps"),
        LaunchpadPreset("Alarms", "67a32d95-ef69-46d4-a0b9-854cc62f97f9", ICON_ALARM, "System Apps"),
        LaunchpadPreset("Health", "36d8c6ed-4c83-4fa1-a9e2-8f12dc941f8c", ICON_HEART, "System Apps"),
        LaunchpadPreset("Workout", "fef82c82-7176-4e22-88de-35a3fc18d43f", ICON_BOLT, "System Apps"),
        LaunchpadPreset("Calendar", "6c6c6fc2-1912-4d25-8396-3547d1dfac5b", ICON_CALENDAR, "System Apps"),
        LaunchpadPreset("Reminders", "42a07217-5491-4267-904a-d02a156752b6", ICON_NOTES, "System Apps"),
        LaunchpadPreset("Chat", "0863fc6a-66c5-4f62-ab8a-82ed00a98b5d", ICON_CHAT, "System Apps"),
        LaunchpadPreset("Watchfaces", "18e443ce-38fd-47c8-84d5-6d0c775fbe55", ICON_WATCH, "System Apps"),
        LaunchpadPreset("Missed Calls", "af760190-bfc0-11e4-bb52-0800200c9a66", ICON_BELL, "System Apps"),
        LaunchpadPreset("Timeline", "426ccd53-b380-4d83-8d06-9893de3477ce", ICON_CALENDAR, "System Apps"),
        LaunchpadPreset("Timeline Past", "daae3686-bff6-4ba5-921b-262f847bb6e8", ICON_CALENDAR, "System Apps"),
        LaunchpadPreset("Timeline Future", "79c76b48-6111-4e80-8deb-3119eebef33e", ICON_CALENDAR, "System Apps"),
        LaunchpadPreset("Settings", "07e0d9cb-8957-4bf7-9d42-35bf47caadfe", ICON_GEAR, "System Apps"),
        // Quick toggles
        LaunchpadPreset("Quiet Time", "2220d805-cf9a-4e12-92b9-5ca778aff6bb", ICON_MOON, "Quick Toggles"),
        LaunchpadPreset("Backlight", "d0f12e6c-97eb-2287-a2f5-115dfaa1d168", ICON_SUN, "Quick Toggles"),
        LaunchpadPreset("Motion Light", "d4f7be63-97e6-4952-b265-dd4bce11c155", ICON_SUN, "Quick Toggles"),
        LaunchpadPreset("Airplane", "88c28c12-7f81-42db-aaa6-14ccef6f27e5", ICON_BOLT, "Quick Toggles"),
        LaunchpadPreset("Touch Toggle", "5cc5a4e8-150d-4ec3-9afc-965e3fdec3c3", ICON_BOLT, "Quick Toggles"),
        LaunchpadPreset("Clear Notifs", "d9c0d758-54bd-45b1-99ac-2a3a889350c9", ICON_BELL, "Quick Toggles"),
    )

    fun defaultSlots(): List<LaunchpadSlot> = listOf(
        // UP button
        LaunchpadSlot("Clairvoyance", "a16c4032-9d5f-4b8c-9e70-3f0c5b9d4003", ICON_COMPASS),
        LaunchpadSlot("Keepebble", "8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01", ICON_NOTES),
        LaunchpadSlot("Shutterbeam", "9d5b3f21-8c4e-4a7b-8d6f-2e9b4a8c3f02", ICON_CAMERA),
        // SELECT button
        LaunchpadSlot("Music", "1f03293d-47af-4f28-b960-f2b02a6dd757", ICON_MUSIC),
        LaunchpadSlot("Notifications", "b2cae818-10f8-46df-ad2b-98ad2254a3c1", ICON_BELL),
        LaunchpadSlot("Weather", "61b22bc8-1e29-460d-a236-3fe409a439ff", ICON_SUN),
        // DOWN button
        LaunchpadSlot("Alarms", "67a32d95-ef69-46d4-a0b9-854cc62f97f9", ICON_ALARM),
        LaunchpadSlot("Health", "36d8c6ed-4c83-4fa1-a9e2-8f12dc941f8c", ICON_HEART),
        LaunchpadSlot("Settings", "07e0d9cb-8957-4bf7-9d42-35bf47caadfe", ICON_GEAR),
    )

    fun normalizeSlots(slots: List<LaunchpadSlot>): List<LaunchpadSlot> =
        List(SLOT_COUNT) { idx ->
            slots.getOrNull(idx)?.let {
                it.copy(
                    name = it.name.trim(),
                    uuid = it.uuid.trim(),
                    iconId = it.iconId.coerceIn(0, ICON_COUNT - 1),
                )
            } ?: LaunchpadSlot()
        }

    /**
     * Packs all 9 slots as: [active(1B), iconId(1B), nameLen(1B), utf8Name(<=MAX_NAME_BYTES)].
     * Maximum payload size = 9 * (3 + 14) = 153 bytes.
     */
    fun packSlots(slots: List<LaunchpadSlot>): ByteArray {
        val norm = normalizeSlots(slots)
        val out = ByteArrayOutputStream(SLOT_COUNT * (3 + MAX_NAME_BYTES))
        for (slot in norm) {
            val active = if (slot.isConfigured) 1 else 0
            val nameBytes = if (active == 1) truncateUtf8(slot.name, MAX_NAME_BYTES) else ByteArray(0)
            out.write(active)
            out.write(slot.iconId.coerceIn(0, ICON_COUNT - 1))
            out.write(nameBytes.size)
            if (nameBytes.isNotEmpty()) {
                out.write(nameBytes)
            }
        }
        return out.toByteArray()
    }

    fun unpackSlots(bytes: ByteArray): List<LaunchpadSlot> {
        val result = ArrayList<LaunchpadSlot>(SLOT_COUNT)
        var pos = 0
        repeat(SLOT_COUNT) {
            if (pos + 3 > bytes.size) {
                result.add(LaunchpadSlot())
                return@repeat
            }
            val active = (bytes[pos].toInt() and 0xFF) != 0
            val iconId = (bytes[pos + 1].toInt() and 0xFF).coerceIn(0, ICON_COUNT - 1)
            val nameLen = (bytes[pos + 2].toInt() and 0xFF)
            pos += 3
            if (pos + nameLen > bytes.size) {
                result.add(LaunchpadSlot())
                return@repeat
            }
            val name = if (active && nameLen > 0) {
                String(bytes, pos, nameLen, Charsets.UTF_8)
            } else ""
            pos += nameLen
            result.add(
                LaunchpadSlot(
                    name = name,
                    uuid = if (active && name.isNotEmpty()) "configured" else "",
                    iconId = iconId,
                ),
            )
        }
        return result
    }

    private fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(maxBytes)
        for (ch in text) {
            val encoded = ch.toString().toByteArray(Charsets.UTF_8)
            if (out.size() + encoded.size > maxBytes) break
            out.write(encoded)
        }
        return out.toByteArray()
    }

    /**
     * Quantizes a 32-bit Android ARGB color to a Pebble 64-color GColor8 byte
     * (`0b11RRGGBB`, each channel rounded to nearest 0/85/170/255 step).
     */
    fun argbToPebbleColor8(argb: Int): UByte {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val r2 = ((r + 42) / 85).coerceIn(0, 3)
        val g2 = ((g + 42) / 85).coerceIn(0, 3)
        val b2 = ((b + 42) / 85).coerceIn(0, 3)
        return (0xC0 or (r2 shl 4) or (g2 shl 2) or b2).toUByte()
    }

    /** Converts a Pebble GColor8 byte (`0xC0..0xFF`) back to opaque ARGB int for UI previews. */
    fun pebbleColor8ToArgb(color8: UByte): Int {
        val v = color8.toInt()
        val r = ((v ushr 4) and 0x03) * 85
        val g = ((v ushr 2) and 0x03) * 85
        val b = (v and 0x03) * 85
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun ensureDistinctAccent(bg: UByte, fg: UByte, accent: UByte): UByte {
        if (accent != bg && accent != fg) return accent
        val candidates = listOf<UByte>(
            0xE0u, // GColorDarkCandyAppleRed (#AA0000)
            0xC7u, // GColorCobaltBlue (#0055FF)
            0xF4u, // GColorOrange (#FF5500)
            0xD3u, // GColorIndigo (#5500FF)
            0xE8u, // GColorWindsorTan (#AA5500)
        )
        return candidates.firstOrNull { it != bg && it != fg } ?: 0xE0u
    }

    data class ParsedPbwApp(
        val name: String,
        val uuid: String,
        val companyName: String,
        val isWatchface: Boolean,
        val suggestedIconId: Int,
    )

    fun isValidUuid(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length != 36) return false
        return runCatching { UUID.fromString(trimmed) }.isSuccess
    }

    fun isValidLaunchableUuid(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length != 36) return false
        val parsed = runCatching { UUID.fromString(trimmed) }.getOrNull() ?: return false
        return parsed != ZERO_UUID && parsed != WATCHAPP_UUID
    }

    fun suggestIconId(name: String, category: String = "", isWatchface: Boolean = false): Int {
        val hay = "$name $category".lowercase()
        return when {
            listOf("note", "keep", "todo", "list", "task", "remind", "check").any { it in hay } -> ICON_NOTES
            listOf("camera", "shutter", "photo", "snap", "pic").any { it in hay } -> ICON_CAMERA
            listOf("compass", "clairvoyance", "map", "nav", "gps", "trail", "park").any { it in hay } -> ICON_COMPASS
            listOf("music", "audio", "spotify", "podcast", "radio", "media", "sound").any { it in hay } -> ICON_MUSIC
            listOf("alarm", "timer", "stopwatch", "chrono", "clock", "countdown").any { it in hay } -> ICON_ALARM
            listOf("notif", "bell", "call", "alert", "ring", "missed").any { it in hay } -> ICON_BELL
            listOf("weather", "sun", "rain", "light", "forecast", "temp", "sky", "backlight").any { it in hay } -> ICON_SUN
            listOf("health", "heart", "step", "fit", "sleep", "pulse", "bpm").any { it in hay } -> ICON_HEART
            listOf("workout", "run", "bolt", "battery", "dash", "power", "touch", "airplane", "sport", "bike").any { it in hay } -> ICON_BOLT
            listOf("calendar", "agenda", "timeline", "event", "schedule", "date").any { it in hay } -> ICON_CALENDAR
            listOf("chat", "sms", "msg", "message", "mail", "voice", "snowy", "text", "reply").any { it in hay } -> ICON_CHAT
            listOf("setting", "config", "gear", "tool", "pref", "util").any { it in hay } -> ICON_GEAR
            listOf("quiet", "moon", "night", "dnd", "sleep mode").any { it in hay } -> ICON_MOON
            isWatchface || listOf("watchface", "watch").any { it in hay } -> ICON_WATCH
            else -> ICON_STAR
        }
    }

    /**
     * Extracts app metadata (`uuid`, `shortName`/`longName`, `companyName`, `watchface`)
     * from a `.pbw` ZIP stream without touching disk. Returns null on malformed ZIPs,
     * oversized `appinfo.json` (>64 KB), missing name, or non-launchable UUIDs.
     */
    fun parsePbwBytes(input: InputStream): ParsedPbwApp? {
        return try {
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val entryName = entry.name.replace('\\', '/').lowercase()
                    if (!entry.isDirectory && (entryName == "appinfo.json" || entryName.endsWith("/appinfo.json"))) {
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        var total = 0
                        while (true) {
                            val read = zip.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_APPINFO_BYTES) return null
                            out.write(buf, 0, read)
                        }
                        val obj = appInfoJson.parseToJsonElement(out.toString(Charsets.UTF_8.name())).jsonObject
                        val uuid = obj["uuid"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (!isValidLaunchableUuid(uuid)) return null
                        val shortName = obj["shortName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val longName = obj["longName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val name = shortName.ifBlank { longName }.trim()
                        if (name.isBlank()) return null
                        val company = obj["companyName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        val isWatchface = obj["watchapp"]
                            ?.let { runCatching { it.jsonObject["watchface"]?.jsonPrimitive?.booleanOrNull }.getOrNull() }
                            ?: false
                        return ParsedPbwApp(
                            name = name,
                            uuid = uuid.lowercase(),
                            companyName = company,
                            isWatchface = isWatchface,
                            suggestedIconId = suggestIconId(name, "", isWatchface),
                        )
                    }
                    entry = zip.nextEntry
                }
                null
            }
        } catch (_: Throwable) {
            null
        }
    }
}
