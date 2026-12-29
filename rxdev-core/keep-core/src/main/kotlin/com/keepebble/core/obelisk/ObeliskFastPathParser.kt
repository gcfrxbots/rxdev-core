package com.keepebble.core.obelisk

import java.util.Locale

enum class ObeliskRingerMode {
    SILENT,
    VIBRATE,
    NORMAL,
    DND,
}

sealed interface FastPathIntent {
    data class SetTimer(val seconds: Int, val label: String = "") : FastPathIntent
    data class SetAlarm(val hour24: Int, val minute: Int, val label: String = "") : FastPathIntent
    data class SetRinger(val mode: ObeliskRingerMode) : FastPathIntent
    data class ToggleFlashlight(val enabled: Boolean) : FastPathIntent
    data class LaunchPebbleApp(val appName: String) : FastPathIntent
}

/**
 * Ultra-fast (<1 ms) conservative parser for unambiguous single-intent device/watch commands.
 * Returns null for anything complex, multi-intent, conversational, or personal-context related
 * so Gemini handles those cleanly.
 */
object ObeliskFastPathParser {
    private val disqualifySubstrings = listOf(
        "?",
        " and ",
        " then ",
        " also ",
        "remind",
        "what",
        "who",
        "when",
        "where",
        "why",
        "how",
        "tell ",
        "ask ",
        "quest",
        "text ",
        "email",
    )

    private val numberWords = mapOf(
        "a" to 1,
        "an" to 1,
        "one" to 1,
        "two" to 2,
        "three" to 3,
        "four" to 4,
        "five" to 5,
        "six" to 6,
        "seven" to 7,
        "eight" to 8,
        "nine" to 9,
        "ten" to 10,
        "eleven" to 11,
        "twelve" to 12,
        "thirteen" to 13,
        "fourteen" to 14,
        "fifteen" to 15,
        "sixteen" to 16,
        "seventeen" to 17,
        "eighteen" to 18,
        "nineteen" to 19,
        "twenty" to 20,
        "thirty" to 30,
        "forty" to 40,
        "fifty" to 50,
        "sixty" to 60,
    )

    private val durationPartRegex = Regex(
        """(\d+|half\s+an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|an?)\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\b""",
    )

    private val timerCompoundRegex = Regex(
        """^(?:(?:set|start|make|create)\s+)?(?:a\s+)?(?:(?<label1>[a-z][a-z0-9'\- ]{0,18}?)\s+)?timer\s+(?:for\s+)?(?<dur>.+?)(?:\s+(?:called|named|for|label)\s+(?<label2>[a-z0-9'\- ]{1,20}))?$""",
    )

    private val timerPrefixRegex = Regex(
        """^(?:(?:set|start|make|create)\s+)?(?:a\s+)?(?<dur>(?:\d+|half\s+an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|an?)\s*(?:hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)(?:\s+(?:\d+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty)\s*(?:minutes?|mins?|m|seconds?|secs?|s))?)\s*(?:(?<label>[a-z][a-z0-9'\- ]{0,18}?)\s+)?timer$""",
    )

    private val alarmRegex = Regex(
        """^(?:(?:set|make|create)\s+)?(?:an?\s+)?(?:alarm|wake\s+me(?:\s+up)?)\s+(?:for|at)\s+(?<h>\d{1,2})(?::(?<m>\d{2}))?\s*(?<ampm>a\.?m\.?|p\.?m\.?)?(?:\s+(?:called|named|for|label)\s+(?<label>[a-z0-9'\- ]{1,20}))?$""",
    )

    private val openAppRegex = Regex("""^(?:open|launch|start)\s+(?:the\s+)?(?<app>[a-z0-9][a-z0-9 \-]{0,24}?)(?:\s+app)?$""")

    private val watchappAliases = mapOf(
        "notes" to "Keepebble",
        "keep" to "Keepebble",
        "shopping list" to "Keepebble",
        "grocery list" to "Keepebble",
        "lists" to "Keepebble",
        "quests" to "Clairvoyance",
        "quest log" to "Clairvoyance",
        "compass" to "Clairvoyance",
        "stress" to "HealthLog",
        "heart rate" to "HealthLog",
        "hrv" to "HealthLog",
        "camera" to "Shutterbeam",
    )

    fun parse(
        rawUtterance: String,
        knownAppNames: Collection<String> = emptyList(),
        nowHour24: Int = 12,
        nowMinute: Int = 0,
    ): FastPathIntent? {
        val trimmed = rawUtterance.trim()
        if (trimmed.length < 3 || trimmed.length > 80) return null
        val lower = trimmed.lowercase(Locale.US)
            .replace(Regex("""[.,!]+$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

        if (disqualifySubstrings.any { lower.contains(it) }) return null

        parsePebbleQuickToggle(lower)?.let { return it }
        parseRinger(lower)?.let { return it }
        parseFlashlight(lower)?.let { return it }
        parseTimer(lower)?.let { return it }
        parseAlarm(lower, nowHour24, nowMinute)?.let { return it }
        parseLaunchApp(lower, knownAppNames)?.let { return it }

        return null
    }

    private fun parsePebbleQuickToggle(lower: String): FastPathIntent.LaunchPebbleApp? {
        val normalized = lower
            .removePrefix("please ")
            .removeSuffix(" please")
            .trim()
        return when (normalized) {
            "quiet time",
            "turn on quiet time",
            "turn off quiet time",
            "toggle quiet time",
            -> FastPathIntent.LaunchPebbleApp("Quiet Time")

            "clear notifications",
            "clear my notifications",
            "clear watch notifications",
            "clear notifs",
            -> FastPathIntent.LaunchPebbleApp("Clear Notifs")

            "toggle backlight",
            "watch backlight",
            "backlight",
            -> FastPathIntent.LaunchPebbleApp("Backlight")

            "watch airplane mode",
            "airplane mode",
            "toggle airplane mode",
            -> FastPathIntent.LaunchPebbleApp("Airplane")

            "take a photo",
            "take a picture",
            "take photo",
            "open camera",
            -> FastPathIntent.LaunchPebbleApp("Shutterbeam")

            else -> null
        }
    }

    private fun parseRinger(lower: String): FastPathIntent.SetRinger? {
        val normalized = lower
            .removePrefix("please ")
            .removeSuffix(" please")
            .trim()
        return when (normalized) {
            "mute",
            "mute phone",
            "mute my phone",
            "silence",
            "silence phone",
            "silence my phone",
            "silent",
            "silent mode",
            "turn on silent",
            "turn on silent mode",
            "set phone to silent",
            -> FastPathIntent.SetRinger(ObeliskRingerMode.SILENT)

            "vibrate",
            "vibrate mode",
            "set phone to vibrate",
            "put phone on vibrate",
            "put my phone on vibrate",
            -> FastPathIntent.SetRinger(ObeliskRingerMode.VIBRATE)

            "unmute",
            "unmute phone",
            "unmute my phone",
            "ring on",
            "ringer on",
            "sound on",
            "turn sound on",
            "turn on sound",
            "turn off silent",
            "normal mode",
            -> FastPathIntent.SetRinger(ObeliskRingerMode.NORMAL)

            "do not disturb",
            "dnd",
            "turn on do not disturb",
            "enable do not disturb",
            "quiet mode",
            -> FastPathIntent.SetRinger(ObeliskRingerMode.DND)

            else -> null
        }
    }

    private fun parseFlashlight(lower: String): FastPathIntent.ToggleFlashlight? {
        val normalized = lower.removePrefix("please ").removeSuffix(" please").trim()
        return when (normalized) {
            "flashlight on",
            "turn on flashlight",
            "turn on the flashlight",
            "turn flashlight on",
            "torch on",
            "turn on torch",
            -> FastPathIntent.ToggleFlashlight(true)

            "flashlight off",
            "turn off flashlight",
            "turn off the flashlight",
            "turn flashlight off",
            "torch off",
            "turn off torch",
            -> FastPathIntent.ToggleFlashlight(false)

            else -> null
        }
    }

    private fun parseTimer(lower: String): FastPathIntent.SetTimer? {
        val normalized = lower.removePrefix("please ").replace('-', ' ').trim()
        val m1 = timerPrefixRegex.matchEntire(normalized)
        if (m1 != null) {
            val durStr = m1.groups["dur"]?.value.orEmpty()
            val sec = parseDurationSeconds(durStr) ?: return null
            if (sec !in 1..86_400) return null
            val rawLabel = m1.groups["label"]?.value.orEmpty().trim()
            return FastPathIntent.SetTimer(sec, cleanLabel(rawLabel))
        }

        val m2 = timerCompoundRegex.matchEntire(normalized)
        if (m2 != null) {
            val durStr = m2.groups["dur"]?.value.orEmpty()
            val sec = parseDurationSeconds(durStr) ?: return null
            if (sec !in 1..86_400) return null
            val labelRaw = m2.groups["label2"]?.value?.ifBlank { null }
                ?: m2.groups["label1"]?.value.orEmpty()
            return FastPathIntent.SetTimer(sec, cleanLabel(labelRaw))
        }
        return null
    }

    private fun parseDurationSeconds(durStr: String): Int? {
        val cleaned = durStr.trim().replace(Regex("""\s+"""), " ")
        if (cleaned == "half hour" || cleaned == "half an hour") return 1800
        if (cleaned == "quarter hour" || cleaned == "quarter of an hour") return 900
        val matches = durationPartRegex.findAll(cleaned).toList()
        if (matches.isEmpty()) return null
        val stripped = durationPartRegex.replace(cleaned, "").trim()
        if (stripped.isNotEmpty()) return null

        var totalSec = 0
        for (match in matches) {
            val numTok = match.groupValues[1].trim()
            val unitTok = match.groupValues[2].trim()
            if (numTok == "half an" && unitTok.startsWith("h")) {
                totalSec += 1800
                continue
            }
            val n = numTok.toIntOrNull() ?: numberWords[numTok] ?: return null
            if (n <= 0) return null
            totalSec += when {
                unitTok.startsWith("h") -> n * 3600
                unitTok.startsWith("m") -> n * 60
                unitTok.startsWith("s") -> n
                else -> return null
            }
        }
        return totalSec.takeIf { it > 0 }
    }

    private fun parseAlarm(
        lower: String,
        nowHour24: Int,
        nowMinute: Int,
    ): FastPathIntent.SetAlarm? {
        val normalized = lower.removePrefix("please ").trim()
        val m = alarmRegex.matchEntire(normalized) ?: return null
        val rawHour = m.groups["h"]?.value?.toIntOrNull() ?: return null
        val minute = m.groups["m"]?.value?.toIntOrNull() ?: 0
        val ampm = m.groups["ampm"]?.value?.replace(".", "").orEmpty()
        if (minute !in 0..59) return null

        val hour24 = when {
            ampm == "pm" -> {
                if (rawHour !in 1..12) return null
                if (rawHour == 12) 12 else rawHour + 12
            }
            ampm == "am" -> {
                if (rawHour !in 1..12) return null
                if (rawHour == 12) 0 else rawHour
            }
            rawHour in 13..23 -> rawHour
            rawHour == 0 -> 0
            rawHour in 1..12 -> {
                val curTotal = nowHour24 * 60 + nowMinute
                val amH = if (rawHour == 12) 0 else rawHour
                val pmH = if (rawHour == 12) 12 else rawHour + 12
                val amNext = amH * 60 + minute
                val pmNext = pmH * 60 + minute
                when {
                    amNext > curTotal -> amH
                    pmNext > curTotal -> pmH
                    else -> amH
                }
            }
            else -> return null
        }

        val label = cleanLabel(m.groups["label"]?.value.orEmpty())
        return FastPathIntent.SetAlarm(hour24 = hour24, minute = minute, label = label)
    }

    private fun parseLaunchApp(
        lower: String,
        knownAppNames: Collection<String>,
    ): FastPathIntent.LaunchPebbleApp? {
        val m = openAppRegex.matchEntire(lower.removePrefix("please ").trim()) ?: return null
        val requested = m.groups["app"]?.value?.trim().orEmpty()
        if (requested.isEmpty()) return null

        if (knownAppNames.isNotEmpty()) {
            knownAppNames.firstOrNull { it.trim().equals(requested, ignoreCase = true) }?.let {
                return FastPathIntent.LaunchPebbleApp(it.trim())
            }
        }

        if (requested == "timer" && knownAppNames.isNotEmpty()) {
            knownAppNames.firstOrNull { it.contains("timer", ignoreCase = true) }?.let {
                return FastPathIntent.LaunchPebbleApp(it.trim())
            }
        }

        val aliasTarget = watchappAliases[requested]
        if (aliasTarget != null && (knownAppNames.isEmpty() || knownAppNames.any { it.equals(aliasTarget, ignoreCase = true) })) {
            return FastPathIntent.LaunchPebbleApp(aliasTarget)
        }

        return null
    }

    private fun cleanLabel(raw: String): String {
        val cleaned = raw.trim().replace(Regex("""^(?:a|an|my|the)\s+"""), "")
        if (cleaned.isEmpty() || cleaned == "for") return ""
        return cleaned.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
            .take(ObeliskProtocol.MAX_LABEL_BYTES)
    }

    fun formatDurationShort(seconds: Int): String {
        val s = seconds.coerceAtLeast(1)
        val h = s / 3600
        val m = (s % 3600) / 60
        val rem = s % 60
        return buildString {
            if (h > 0) append("${h}h")
            if (m > 0) {
                if (isNotEmpty()) append(' ')
                append("${m}m")
            }
            if (rem > 0 && h == 0) {
                if (isNotEmpty()) append(' ')
                append("${rem}s")
            }
        }
    }

    fun formatTime12h(hour24: Int, minute: Int): String {
        val ampm = if (hour24 >= 12) "PM" else "AM"
        val h12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return if (minute == 0) "$h12:00 $ampm" else "$h12:${"%02d".format(minute)} $ampm"
    }
}
