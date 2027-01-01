package com.keepebble.core.foodvisor

import kotlin.math.abs
import kotlin.math.hypot

data class FoodvisorObservedNode(
    val text: String,
    val contentDescription: String = "",
    val viewId: String = "",
    val centerXFrac: Float = 0.5f,
    val centerYFrac: Float = 0.2f,
    val heightPx: Int = 0,
)

data class FoodvisorCalorieReading(
    val remainingKcal: Int,
    val goalKcal: Int = 0,
    val eatenKcal: Int = 0,
    val burnedKcal: Int = 0,
)

/**
 * Pure parser for extracting remaining daily calories (and optional goal/eaten/burned breakdown)
 * from either Foodvisor's Journal screen nodes or Foodvisor's home screen widget RemoteViews nodes.
 */
object FoodvisorCalorieParser {
    private val TIME_REGEX = Regex("""\b\d{1,2}:\d{2}\b""")
    private val DATE_SLASH_REGEX = Regex("""\b\d{1,2}/\d{1,2}(?:/\d{2,4})?\b""")
    private val PERCENT_REGEX = Regex("""\d+\s*%""")
    private val MACRO_OR_WEIGHT_REGEX = Regex("""\b\d+(?:[.,]\d+)?\s*(?:g|mg|kg|lb|lbs|oz|ml|l|cm|ft|in)\b""", RegexOption.IGNORE_CASE)
    private val STEPS_REGEX = Regex("""\bstep(?:s)?\b""", RegexOption.IGNORE_CASE)
    private val NUMBER_WITH_SIGN_REGEX = Regex("""(?<![A-Za-z0-9/])([+\-−]?)\s*(\d{1,3}(?:[,\s]\d{3})+|\d{1,5})(?![A-Za-z0-9/])""")
    private val PURE_NUMBER_REGEX = Regex("""^\s*([+\-−]?)\s*(\d{1,3}(?:[,\s]\d{3})+|\d{1,5})\s*(?:kcal|cal(?:ories?)?)?\s*$""", RegexOption.IGNORE_CASE)
    private val INLINE_REMAINING_REGEX = Regex(
        """([+\-−]?)\s*(\d{1,3}(?:[,\s]\d{3})+|\d{1,5})\s*(?:kcal|cal(?:ories?)?)?\s*(?:left|remaining|restantes?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val INLINE_REMAINING_PREFIX_REGEX = Regex(
        """(?:remaining|left|restantes?|to\s+go)[:\s]+([+\-−]?)\s*(\d{1,3}(?:[,\s]\d{3})+|\d{1,5})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val INLINE_OVER_REGEX = Regex(
        """(\d{1,3}(?:[,\s]\d{3})+|\d{1,5})\s*(?:kcal|cal(?:ories?)?)?\s*(?:over(?:\s+budget|\s+goal)?|exceeded)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FRACTION_REGEX = Regex(
        """(\d{1,3}(?:[,\s]\d{3})+|\d{1,5})\s*/\s*(\d{1,3}(?:[,\s]\d{3})+|\d{1,5})\s*(?:kcal|cal)?""",
        RegexOption.IGNORE_CASE,
    )

    private val REMAINING_KEYWORDS = listOf("remaining", "left", "kcal left", "cal left", "restante", "to go")
    private val OVER_KEYWORDS = listOf("over budget", "over goal", "over", "exceeded", "dépassé")
    private val EATEN_KEYWORDS = listOf("eaten", "consumed", "intake", "food", "mangé")
    private val BURNED_KEYWORDS = listOf("burned", "activity", "exercise", "active", "brûlé")
    private val GOAL_KEYWORDS = listOf("goal", "target", "objectif", "budget")
    private val NOISE_KEYWORDS = listOf("protein", "carb", "fat", "fiber", "fibre", "water", "streak", "step", "bpm", "weight")

    private data class NormalizedNode(
        val text: String,
        val lower: String,
        val viewIdLower: String,
        val centerX: Float,
        val centerY: Float,
        val heightPx: Int,
    )

    fun parseJournalNodes(nodes: List<FoodvisorObservedNode>): FoodvisorCalorieReading? {
        if (nodes.isEmpty()) return null
        val norm = normalizeNodes(nodes)

        val (goalKcal, eatenKcal, burnedKcal) = extractBreakdown(norm, maxY = 0.65f)

        // Pass 1: inline labeled match in upper 58% of screen
        for (n in norm) {
            if (n.centerY > 0.58f) continue
            parseInlineRemaining(n.text)?.let { rem ->
                return FoodvisorCalorieReading(
                    remainingKcal = rem,
                    goalKcal = goalKcal,
                    eatenKcal = eatenKcal,
                    burnedKcal = burnedKcal,
                )
            }
        }

        // Pass 1b: viewId hint (e.g. remaining_calories / kcal_left)
        val viewIdMatch = norm
            .filter { it.centerY <= 0.58f && (it.viewIdLower.contains("remain") || it.viewIdLower.contains("left_cal") || it.viewIdLower.contains("calories_left")) }
            .firstNotNullOfOrNull { parsePureCalorieNumber(it.text) }
        if (viewIdMatch != null) {
            return FoodvisorCalorieReading(viewIdMatch, goalKcal, eatenKcal, burnedKcal)
        }

        // Pass 1c: numeric node spatially closest to a "remaining" / "left" / "over" label node in upper 55%
        val numericCandidates = norm.filter { n ->
            n.centerY <= 0.55f && !isNoiseText(n.text) && parsePureCalorieNumber(n.text) != null
        }
        val labelNodes = norm.filter { n ->
            n.centerY <= 0.55f &&
                (hasAnyKeyword(n.lower, REMAINING_KEYWORDS) || isExactOverLabel(n.lower))
        }
        if (labelNodes.isNotEmpty() && numericCandidates.isNotEmpty()) {
            var bestNode: NormalizedNode? = null
            var bestScore = Float.MAX_VALUE
            var bestNegate = false
            for (lbl in labelNodes) {
                val isOver = isExactOverLabel(lbl.lower) && !hasAnyKeyword(lbl.lower, REMAINING_KEYWORDS)
                for (num in numericCandidates) {
                    val value = parsePureCalorieNumber(num.text) ?: continue
                    if (abs(value) > 9999) continue
                    val dist = hypot((num.centerX - lbl.centerX).toDouble(), (num.centerY - lbl.centerY).toDouble()).toFloat()
                    if (dist <= 0.24f) {
                        val heightBonus = (num.heightPx.coerceIn(0, 180) / 180f) * 0.08f
                        val score = dist - heightBonus
                        if (score < bestScore) {
                            bestScore = score
                            bestNode = num
                            bestNegate = isOver && value > 0
                        }
                    }
                }
            }
            if (bestNode != null) {
                val rawVal = parsePureCalorieNumber(bestNode.text)!!
                val finalVal = if (bestNegate) -rawVal else rawVal
                return FoodvisorCalorieReading(finalVal, goalKcal, eatenKcal, burnedKcal)
            }
        }

        // Pass 2: top-center hero fallback (Foodvisor Journal places remaining calories top-center)
        val hero = numericCandidates
            .filter { n ->
                n.centerX in 0.26f..0.74f &&
                    n.centerY in 0.05f..0.42f &&
                    (parsePureCalorieNumber(n.text)?.let { it in -9999..9999 } == true)
            }
            .maxWithOrNull(
                compareBy<NormalizedNode>(
                    { it.heightPx },
                    { -hypot((it.centerX - 0.50f).toDouble(), (it.centerY - 0.20f).toDouble()) },
                ),
            )

        if (hero != null) {
            val value = parsePureCalorieNumber(hero.text)!!
            return FoodvisorCalorieReading(
                remainingKcal = value,
                goalKcal = goalKcal,
                eatenKcal = eatenKcal,
                burnedKcal = burnedKcal,
            )
        }

        // Pass 3: compute from eaten + goal (+ burned) if explicitly available
        if (goalKcal > 0 && eatenKcal >= 0) {
            val computed = goalKcal + burnedKcal - eatenKcal
            if (computed in -9999..9999) {
                return FoodvisorCalorieReading(computed, goalKcal, eatenKcal, burnedKcal)
            }
        }

        return null
    }

    fun parseWidgetNodes(nodes: List<FoodvisorObservedNode>): FoodvisorCalorieReading? {
        if (nodes.isEmpty()) return null
        val norm = normalizeNodes(nodes)
        val (goalKcal, eatenKcal, burnedKcal) = extractBreakdown(norm, maxY = 1.0f)

        // 1. Inline remaining / over strings
        for (n in norm) {
            parseInlineRemaining(n.text)?.let { rem ->
                return FoodvisorCalorieReading(rem, goalKcal, eatenKcal, burnedKcal)
            }
        }

        // 2. View ID hints
        val idMatch = norm
            .filter { it.viewIdLower.contains("remain") || it.viewIdLower.contains("left") }
            .firstNotNullOfOrNull { parsePureCalorieNumber(it.text) }
        if (idMatch != null) {
            return FoodvisorCalorieReading(idMatch, goalKcal, eatenKcal, burnedKcal)
        }

        // 3. Explicit label + neighbor numeric node
        val numericNodes = norm.filter { !isNoiseText(it.text) && parsePureCalorieNumber(it.text) != null }
        val hasRemainingLabel = norm.any { hasAnyKeyword(it.lower, REMAINING_KEYWORDS) }
        val hasOverLabel = norm.any { isExactOverLabel(it.lower) }
        if ((hasRemainingLabel || hasOverLabel) && numericNodes.isNotEmpty()) {
            val hero = numericNodes
                .filter { (parsePureCalorieNumber(it.text) ?: 0) in -9999..9999 }
                .maxByOrNull { it.heightPx }
                ?: numericNodes.first()
            val value = parsePureCalorieNumber(hero.text)!!
            val finalVal = if (hasOverLabel && !hasRemainingLabel && value > 0) -value else value
            return FoodvisorCalorieReading(finalVal, goalKcal, eatenKcal, burnedKcal)
        }

        // 4. "eaten / goal" fraction format inside widget (e.g. "760 / 2,000 kcal")
        for (n in norm) {
            val m = FRACTION_REGEX.find(n.text) ?: continue
            val first = parseCleanInt(m.groupValues[1]) ?: continue
            val second = parseCleanInt(m.groupValues[2]) ?: continue
            if (second in 500..9999 && first in 0..9999) {
                val rem = second + burnedKcal - first
                return FoodvisorCalorieReading(rem, goalKcal = second, eatenKcal = first, burnedKcal = burnedKcal)
            }
        }

        // 5. Compute if goal & eaten were labeled separately
        if (goalKcal > 0 && eatenKcal > 0) {
            return FoodvisorCalorieReading(goalKcal + burnedKcal - eatenKcal, goalKcal, eatenKcal, burnedKcal)
        }

        // 6. Single prominent calorie number fallback
        val kcalTagged = norm.firstOrNull {
            !isNoiseText(it.text) &&
                it.lower.contains("kcal") &&
                !hasAnyKeyword(it.lower, EATEN_KEYWORDS + BURNED_KEYWORDS + GOAL_KEYWORDS)
        }
        if (kcalTagged != null) {
            extractFirstCalorieInt(kcalTagged.text)?.let {
                return FoodvisorCalorieReading(it, goalKcal, eatenKcal, burnedKcal)
            }
        }

        return null
    }

    private fun extractBreakdown(norm: List<NormalizedNode>, maxY: Float): Triple<Int, Int, Int> {
        var goal = 0
        var eaten = 0
        var burned = 0
        val scoped = norm.filter { it.centerY <= maxY && !isNoiseText(it.text) }

        fun findValueFor(keywords: List<String>, minVal: Int, maxVal: Int): Int {
            // Inline first
            for (n in scoped) {
                if (hasAnyKeyword(n.lower, keywords)) {
                    val v = extractFirstCalorieInt(n.text)?.let(::abs)
                    if (v != null && v in minVal..maxVal) return v
                }
            }
            // Nearby pure number node
            val labels = scoped.filter { hasAnyKeyword(it.lower, keywords) && parsePureCalorieNumber(it.text) == null }
            val nums = scoped.filter { parsePureCalorieNumber(it.text) != null }
            var best = 0
            var bestDist = 0.22f
            for (lbl in labels) {
                for (num in nums) {
                    val v = abs(parsePureCalorieNumber(num.text) ?: continue)
                    if (v !in minVal..maxVal) continue
                    val d = hypot((num.centerX - lbl.centerX).toDouble(), (num.centerY - lbl.centerY).toDouble()).toFloat()
                    if (d < bestDist) {
                        bestDist = d
                        best = v
                    }
                }
            }
            return best
        }

        goal = findValueFor(GOAL_KEYWORDS, 500, 9999)
        eaten = findValueFor(EATEN_KEYWORDS, 0, 9999)
        burned = findValueFor(BURNED_KEYWORDS, 0, 5000)

        // Check fraction format if goal/eaten still missing
        if (goal == 0) {
            for (n in scoped) {
                val m = FRACTION_REGEX.find(n.text) ?: continue
                val first = parseCleanInt(m.groupValues[1]) ?: continue
                val second = parseCleanInt(m.groupValues[2]) ?: continue
                if (second in 500..9999 && first in 0..9999) {
                    goal = second
                    if (eaten == 0) eaten = first
                    break
                }
            }
        }
        return Triple(goal, eaten, burned)
    }

    private fun parseInlineRemaining(text: String): Int? {
        if (isNoiseText(text)) return null
        INLINE_OVER_REGEX.find(text)?.let { m ->
            val v = parseCleanInt(m.groupValues[1]) ?: return@let
            if (v in 0..9999) return -v
        }
        INLINE_REMAINING_REGEX.find(text)?.let { m ->
            val sign = m.groupValues[1]
            val v = parseCleanInt(m.groupValues[2]) ?: return@let
            if (v in 0..9999) return applySign(sign, v)
        }
        INLINE_REMAINING_PREFIX_REGEX.find(text)?.let { m ->
            val sign = m.groupValues[1]
            val v = parseCleanInt(m.groupValues[2]) ?: return@let
            if (v in 0..9999) return applySign(sign, v)
        }
        return null
    }

    private fun parsePureCalorieNumber(text: String): Int? {
        val m = PURE_NUMBER_REGEX.matchEntire(text) ?: return null
        val v = parseCleanInt(m.groupValues[2]) ?: return null
        if (v !in 0..9999) return null
        return applySign(m.groupValues[1], v)
    }

    private fun extractFirstCalorieInt(text: String): Int? {
        if (TIME_REGEX.containsMatchIn(text) || DATE_SLASH_REGEX.containsMatchIn(text)) return null
        val m = NUMBER_WITH_SIGN_REGEX.find(text) ?: return null
        val v = parseCleanInt(m.groupValues[2]) ?: return null
        return applySign(m.groupValues[1], v)
    }

    private fun applySign(sign: String, value: Int): Int =
        if (sign == "-" || sign == "−") -value else value

    private fun parseCleanInt(raw: String): Int? =
        raw.replace(",", "").replace(" ", "").trim().toIntOrNull()

    private fun isNoiseText(text: String): Boolean {
        val lower = text.lowercase()
        if (TIME_REGEX.containsMatchIn(text)) return true
        if (DATE_SLASH_REGEX.containsMatchIn(text)) return true
        if (PERCENT_REGEX.containsMatchIn(text)) return true
        if (STEPS_REGEX.containsMatchIn(text)) return true
        if (MACRO_OR_WEIGHT_REGEX.containsMatchIn(text) && !lower.contains("kcal") && !lower.contains("cal")) return true
        if (NOISE_KEYWORDS.any { lower.contains(it) } && !lower.contains("kcal") && !lower.contains("cal")) return true
        return false
    }

    private fun hasAnyKeyword(lower: String, keywords: List<String>): Boolean =
        keywords.any { kw -> lower.contains(kw) }

    private fun isExactOverLabel(lower: String): Boolean =
        OVER_KEYWORDS.any { kw ->
            if (kw == "over") Regex("""\bover\b""").containsMatchIn(lower)
            else lower.contains(kw)
        }

    private fun normalizeNodes(nodes: List<FoodvisorObservedNode>): List<NormalizedNode> {
        val out = ArrayList<NormalizedNode>(nodes.size * 2)
        for (node in nodes) {
            val idLower = node.viewId.lowercase()
            val t = node.text.trim()
            if (t.isNotEmpty()) {
                out.add(NormalizedNode(t, t.lowercase(), idLower, node.centerXFrac, node.centerYFrac, node.heightPx))
            }
            val cd = node.contentDescription.trim()
            if (cd.isNotEmpty() && !cd.equals(t, ignoreCase = true)) {
                out.add(NormalizedNode(cd, cd.lowercase(), idLower, node.centerXFrac, node.centerYFrac, node.heightPx))
            }
        }
        return out
    }
}
