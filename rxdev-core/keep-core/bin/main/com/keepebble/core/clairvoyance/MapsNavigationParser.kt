package com.keepebble.core.clairvoyance

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class DestinationHintConfidence {
    NONE,
    LOW,
    MEDIUM,
    HIGH,
}

data class ParsedMapsNotification(
    val isNavigation: Boolean,
    val destinationHint: String? = null,
    val confidence: DestinationHintConfidence = DestinationHintConfidence.NONE,
    val remainingDistanceMeters: Int? = null,
)

/**
 * Pure-Kotlin parser and matcher for Google Maps notifications, UI labels,
 * and geocoded / place-search destination disambiguation.
 */
object MapsNavigationParser {

    private val NON_NAV_PHRASES = listOf(
        "location sharing",
        "offline map",
        "downloading",
        "timeline",
        "contributing",
        "parking location",
    )

    private val NAV_PHRASES = listOf(
        "exit navigation",
        "stop navigation",
        "rerouting",
        "searching for gps",
        "arriving",
        "head north",
        "head south",
        "head east",
        "head west",
        "turn left",
        "turn right",
        "your destination",
    )

    private val ETA_REGEX = Regex("""\b\d+\s*(min|mins|hr|hrs|h)\b""", RegexOption.IGNORE_CASE)
    private val DIST_CHECK_REGEX = Regex("""\b\d+(?:\.\d+)?\s*(mi|miles|km|ft|m)\b""", RegexOption.IGNORE_CASE)
    private val DIST_EXTRACT_REGEX = Regex(
        """(\d+(?:,\d{3})*(?:\.\d+)?)\s*(miles|mi|km|ft|m)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PURE_ETA_REGEX = Regex(
        """^(?:\d+\s*(?:hr|hrs|h|min|mins|m|sec|s)\s*)+$""",
        RegexOption.IGNORE_CASE,
    )
    private val PURE_DIST_REGEX = Regex(
        """^\d+(?:,\d{3})*(?:\.\d+)?\s*(?:miles|mi|km|ft|m)(?:\s+left)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val PURE_TIME_REGEX = Regex(
        """^(?:\d{1,2}:\d{2}\s*(?:am|pm)?(?:\s*eta)?|eta\s*\d{1,2}:\d{2}\s*(?:am|pm)?|\d+\s*min\s*·.*)$""",
        RegexOption.IGNORE_CASE,
    )

    private val MANEUVER_PREFIXES = listOf(
        "turn ",
        "slight ",
        "sharp ",
        "keep ",
        "merge ",
        "take exit",
        "exit ",
        "head ",
        "continue",
        "u-turn",
        "make a u-turn",
        "at the roundabout",
        "use the ",
        "stay ",
        "follow ",
        "enter ",
        "onto ",
    )

    private val STATUS_EXACT = setOf(
        "rerouting",
        "searching for gps",
        "your destination is",
        "arriving",
        "exit navigation",
        "stop navigation",
        "google maps",
        "maps",
        "driving",
        "walking",
        "cycling",
        "transit",
        "navigating",
        "navigation",
        "eta",
    )

    private val UI_CHROME_EXACT = setOf(
        "your location",
        "choose destination",
        "choose starting point",
        "search here",
        "search",
        "add stop",
        "set destination",
        "directions",
        "start",
        "start navigation",
        "steps",
        "preview",
        "overview",
        "re-center",
        "recenter",
        "mute",
        "unmute",
        "exit",
        "close",
        "close navigation",
        "exit navigation",
        "options",
        "more",
        "settings",
        "explore",
        "saved",
        "contribute",
        "you",
        "go",
        "drive",
        "walk",
        "bike",
        "transit",
    )

    private val EXPLICIT_DEST_PREFIXES = listOf(
        "destination:",
        "destination ",
        "navigating to ",
        "arriving at ",
        "heading to ",
        "to ",
    )

    private val ROUTE_SUMMARY_PHRASES = listOf(
        "via ",
        "fastest route",
        "best route",
        "no tolls",
        "tolls",
        "heavy traffic",
        "light traffic",
        "typical traffic",
        "similar eta",
        "min slower",
        "min faster",
        "slower",
        "faster",
        "mostly flat",
        "hwy ",
    )

    private val HIGHWAY_ONLY_REGEX = Regex(
        """^(?:i|us|sr|cr|rt|hwy|route)\s*-?\s*\d+\s*[nsew]?$""",
        RegexOption.IGNORE_CASE,
    )

    private val SEGMENT_SPLIT_REGEX = Regex("""[·•|—–\n]+""")

    fun parseNotificationTexts(
        texts: List<String>,
        hasExitAction: Boolean,
        isNavigationCategory: Boolean,
    ): ParsedMapsNotification {
        val cleanedLines = texts.asSequence()
            .flatMap { it.lineSequence() }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        val combinedLower = cleanedLines.joinToString(" ").lowercase(Locale.US)
        if (NON_NAV_PHRASES.any { combinedLower.contains(it) }) {
            return ParsedMapsNotification(isNavigation = false)
        }

        val hasEtaAndDist = ETA_REGEX.containsMatchIn(combinedLower) && DIST_CHECK_REGEX.containsMatchIn(combinedLower)
        val hasNavPhrase = NAV_PHRASES.any { combinedLower.contains(it) }
        val isNavigation = hasExitAction || isNavigationCategory || hasNavPhrase || hasEtaAndDist
        if (!isNavigation) {
            return ParsedMapsNotification(isNavigation = false)
        }

        val remainingDistM = extractRemainingDistanceMeters(cleanedLines)

        // 1) Explicit prefixes ("Destination: Target", "Navigating to Home", "To Target", ...)
        for (line in cleanedLines) {
            val lower = line.lowercase(Locale.US)
            for (prefix in EXPLICIT_DEST_PREFIXES) {
                if (lower.startsWith(prefix)) {
                    val after = line.substring(prefix.length)
                        .split(SEGMENT_SPLIT_REGEX)
                        .firstOrNull { seg -> !isEtaOrDistanceToken(seg.trim()) }
                        ?.trim()
                        .orEmpty()
                    if (after.length >= 2 && !isNoiseOrManeuver(after)) {
                        return ParsedMapsNotification(
                            isNavigation = true,
                            destinationHint = after,
                            confidence = DestinationHintConfidence.HIGH,
                            remainingDistanceMeters = remainingDistM,
                        )
                    }
                }
            }
        }

        // 2) Middot/bullet summary segments strictly on lines containing an ETA duration
        //    (e.g. "14 min · 5.2 mi · 1:05 PM · Target", NEVER "400 ft · Main St")
        for (line in cleanedLines) {
            if (!ETA_REGEX.containsMatchIn(line)) continue
            val segments = line.split(SEGMENT_SPLIT_REGEX)
            for (rawSeg in segments) {
                val seg = rawSeg.trim().trim('(', ')', '"', '\'', '-', '·', '•')
                if (seg.length < 2) continue
                if (isEtaOrDistanceToken(seg)) continue
                if (isNoiseOrManeuver(seg)) continue
                return ParsedMapsNotification(
                    isNavigation = true,
                    destinationHint = seg,
                    confidence = DestinationHintConfidence.HIGH,
                    remainingDistanceMeters = remainingDistM,
                )
            }
        }

        // Do NOT extract "toward <street/highway>" — that is a next-turn cue, not the final destination.
        return ParsedMapsNotification(
            isNavigation = true,
            destinationHint = null,
            confidence = DestinationHintConfidence.NONE,
            remainingDistanceMeters = remainingDistM,
        )
    }

    fun cleanUiDestinationText(raw: String?): String? {
        val input = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        var candidate = input
        val lower = candidate.lowercase(Locale.US)
        for (prefix in EXPLICIT_DEST_PREFIXES) {
            if (lower.startsWith(prefix)) {
                candidate = candidate.substring(prefix.length).trim()
                break
            }
        }
        // Strip trailing ETA/distance middot segments
        val parts = candidate.split(Regex("""[·•|]+"""))
        val keptParts = ArrayList<String>(parts.size)
        for (p in parts) {
            val t = p.trim()
            if (t.isEmpty()) continue
            if (isEtaOrDistanceToken(t)) break
            keptParts.add(t)
        }
        candidate = keptParts.joinToString(" · ").trim()
        if (candidate.length < 2) return null

        val cleanLower = candidate.lowercase(Locale.US)
        if (cleanLower in UI_CHROME_EXACT) return null
        if (ROUTE_SUMMARY_PHRASES.any { cleanLower.contains(it) }) return null
        if (isEtaOrDistanceToken(candidate)) return null
        if (isNoiseOrManeuver(candidate)) return null
        return candidate
    }

    fun pickBestDestinationCandidate(
        candidates: List<ClairvoyanceProtocol.NearbyPoi>,
        query: String,
        expectedRouteDistanceMeters: Int?,
    ): ClairvoyanceProtocol.NearbyPoi? {
        if (candidates.isEmpty()) return null
        val normQuery = normalizeName(query)
        val queryTokens = normQuery.split(' ').filter { it.length >= 2 }.toSet()

        val filtered = if (expectedRouteDistanceMeters != null && expectedRouteDistanceMeters > 0) {
            val maxStraightLine = (expectedRouteDistanceMeters * 1.35 + 600.0).roundToInt()
            candidates.filter { it.distanceMeters <= maxStraightLine }.ifEmpty { candidates }
        } else {
            candidates
        }

        return filtered.minByOrNull { poi ->
            val normName = normalizeName(poi.name)
            val namePenalty = when {
                normQuery.isEmpty() -> 0.5
                normName == normQuery -> 0.0
                normName.contains(normQuery) || normQuery.contains(normName) -> 0.2
                else -> {
                    val nameTokens = normName.split(' ').filter { it.length >= 2 }.toSet()
                    if (queryTokens.isNotEmpty() && nameTokens.isNotEmpty()) {
                        val overlap = queryTokens.count { it in nameTokens }
                        if (overlap > 0) {
                            val ratio = overlap.toDouble() / max(queryTokens.size, nameTokens.size).toDouble()
                            0.7 - (ratio * 0.45)
                        } else {
                            1.2
                        }
                    } else {
                        1.2
                    }
                }
            }

            val distFit = if (expectedRouteDistanceMeters != null && expectedRouteDistanceMeters > 0) {
                val expectedStraight = expectedRouteDistanceMeters * 0.78
                val denom = max(expectedRouteDistanceMeters, 400).toDouble()
                abs(poi.distanceMeters.toDouble() - expectedStraight) / denom
            } else {
                poi.distanceMeters.toDouble() / 25_000.0
            }

            namePenalty + distFit
        }
    }

    internal fun isNoiseOrManeuver(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        if (isEtaOrDistanceToken(trimmed)) return true
        val lower = trimmed.lowercase(Locale.US)
        if (lower in STATUS_EXACT) return true
        if (MANEUVER_PREFIXES.any { lower.startsWith(it) }) return true
        if (ROUTE_SUMMARY_PHRASES.any { lower.contains(it) }) return true
        if (HIGHWAY_ONLY_REGEX.matches(trimmed)) return true
        if (lower.startsWith("toward ")) return true
        if (lower.contains("your destination is")) return true
        if (lower.contains("searching for gps")) return true
        return false
    }

    private fun isEtaOrDistanceToken(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (PURE_ETA_REGEX.matches(t)) return true
        if (PURE_DIST_REGEX.matches(t)) return true
        if (PURE_TIME_REGEX.matches(t)) return true
        if (t.equals("eta", ignoreCase = true)) return true
        // Composite "14 min" / "1 hr 20 min" with surrounding words like "ETA 14 min"
        val stripped = t.replace("ETA", "", ignoreCase = true)
            .replace("left", "", ignoreCase = true)
            .trim()
        if (stripped.isEmpty()) return true
        if (PURE_ETA_REGEX.matches(stripped) || PURE_DIST_REGEX.matches(stripped)) return true
        return false
    }

    private fun extractRemainingDistanceMeters(lines: List<String>): Int? {
        // Prefer lines containing an ETA duration (e.g., "14 min · 5.2 mi")
        val etaLines = lines.filter { ETA_REGEX.containsMatchIn(it) }
        for (line in etaLines) {
            parseDistanceFromLine(line)?.let { return it }
        }
        // Fallback: any line with miles/km
        for (line in lines) {
            val match = DIST_EXTRACT_REGEX.find(line) ?: continue
            val unit = match.groupValues[2].lowercase(Locale.US)
            if (unit == "mi" || unit == "miles" || unit == "km") {
                parseDistanceFromLine(line)?.let { return it }
            }
        }
        return null
    }

    private fun parseDistanceFromLine(line: String): Int? {
        val match = DIST_EXTRACT_REGEX.find(line) ?: return null
        val rawNum = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].lowercase(Locale.US)
        val meters = when (unit) {
            "mi", "miles" -> rawNum * 1609.34
            "km" -> rawNum * 1000.0
            "ft" -> rawNum * 0.3048
            "m" -> rawNum
            else -> return null
        }
        return meters.roundToInt().coerceAtLeast(1)
    }

    private fun normalizeName(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
    }
}
