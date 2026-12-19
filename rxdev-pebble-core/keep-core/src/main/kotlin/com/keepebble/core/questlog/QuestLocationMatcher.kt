package com.keepebble.core.questlog

import java.util.Locale

data class LearnedLocationRule(
    val patternKey: String,
    val label: String,
    val lat: Double,
    val lon: Double,
    val isHome: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Normalizes quest titles into reusable pattern keys and matches future similar quests
 * against learned locations (e.g., "Go to the grocery store" -> "grocery store" -> Food Lion)
 * or falls back to the user's Home address for home chores.
 */
object QuestLocationMatcher {

    private val FILLER_WORDS = setOf(
        "go", "to", "the", "a", "an", "at", "in", "on", "for", "from", "of",
        "get", "buy", "pick", "up", "pickup", "drop", "off", "dropoff",
        "my", "our", "some", "more", "visit", "head", "drive", "walk", "need",
        "needs", "todo", "task", "remember", "please",
    )

    private val HOME_CHORE_KEYWORDS = listOf(
        "clean", "laundry", "dishes", "trash", "garbage", "recycling", "vacuum",
        "mop", "sweep", "water plants", "mow", "lawn", "cook", "dinner",
        "homework", "study", "pack", "unpack", "organize", "feed ", "walk dog",
        "call ", "email ", "pay ", "bill", "home",
    )

    fun extractPatternKey(title: String): String {
        val tokens = normalizeTokens(title)
            .filter { it !in FILLER_WORDS && it.length >= 2 }
        if (tokens.isEmpty()) {
            return normalizeTokens(title).joinToString(" ")
        }
        return tokens.joinToString(" ")
    }

    fun isLikelyHomeQuest(title: String, rawLocationHint: String? = null): Boolean {
        val hintLower = rawLocationHint?.trim()?.lowercase(Locale.US).orEmpty()
        if (hintLower == "home" || hintLower == "at home") return true
        val lower = title.lowercase(Locale.US)
        return HOME_CHORE_KEYWORDS.any { lower.contains(it) }
    }

    fun findLearnedMatch(
        title: String,
        rawLocationHint: String?,
        rules: List<LearnedLocationRule>,
    ): LearnedLocationRule? {
        if (rules.isEmpty()) return null

        val questKey = extractPatternKey(title)
        val questTokens = questKey.split(' ').filter { it.length >= 2 }.toSet()
        val hintKey = rawLocationHint?.let { extractPatternKey(it) }.orEmpty()

        // 1) Exact pattern key match (highest priority, most recently updated)
        val exact = rules
            .filter { it.patternKey.isNotBlank() && (it.patternKey == questKey || (hintKey.isNotBlank() && it.patternKey == hintKey)) }
            .maxByOrNull { it.updatedAtMs }
        if (exact != null) return exact

        // 2) Substring or strong token overlap (e.g. "grocery store" matches "grocery shopping at grocery store")
        var bestRule: LearnedLocationRule? = null
        var bestScore = 0.0
        for (rule in rules) {
            val rk = rule.patternKey.trim()
            if (rk.length < 3) continue
            val ruleTokens = rk.split(' ').filter { it.length >= 2 }.toSet()
            if (ruleTokens.isEmpty()) continue

            val score = when {
                questKey.contains(rk) || rk.contains(questKey) -> 0.90 + (rk.length.coerceAtMost(20) / 200.0)
                hintKey.isNotBlank() && (hintKey.contains(rk) || rk.contains(hintKey)) -> 0.85
                else -> {
                    val overlap = questTokens.count { it in ruleTokens }
                    if (overlap == 0) {
                        0.0
                    } else {
                        val ratio = overlap.toDouble() / ruleTokens.size.toDouble()
                        if (ratio >= 0.5) ratio * 0.8 else 0.0
                    }
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestRule = rule
            }
        }
        return if (bestScore >= 0.5) bestRule else null
    }

    fun resolveQuestLocation(
        quest: QuestLogProtocol.QuestItem,
        explicitOverride: QuestLogProtocol.QuestLocation?,
        learnedRules: List<LearnedLocationRule>,
        homeLocation: QuestLogProtocol.QuestLocation?,
    ): QuestLogProtocol.QuestLocation? {
        if (explicitOverride != null) return explicitOverride
        if (quest.location != null) return quest.location

        val learned = findLearnedMatch(quest.title, quest.rawLocationHint, learnedRules)
        if (learned != null) {
            return QuestLogProtocol.QuestLocation(
                label = learned.label,
                lat = learned.lat,
                lon = learned.lon,
                isHome = learned.isHome,
            )
        }

        if (homeLocation != null && isLikelyHomeQuest(quest.title, quest.rawLocationHint)) {
            return homeLocation.copy(isHome = true)
        }
        return null
    }

    private fun normalizeTokens(raw: String): List<String> {
        return raw.lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() }
    }
}
