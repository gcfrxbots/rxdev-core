package com.keepebble.core.shutterbeam

import kotlin.math.abs

enum class FlashMode {
    OFF,
    AUTO,
    ON,
    TORCH,
    UNKNOWN,
}

data class FlashNodeCandidate(
    val id: Int,
    val viewId: String,
    val labels: List<String>,
    val centerX: Int,
    val centerY: Int,
    val parentKey: String,
    val isClickable: Boolean,
    val isNewAfterTap: Boolean = false,
)

/**
 * Pure Kotlin Flash state classifier and expanded-tray selector optimized for
 * Xiaomi HyperOS 4 Camera (`com.android.camera` / `com.miui.camera`) as well as
 * other stock Android cameras.
 */
object ShutterbeamFlashParser {
    private val AUTO_WORD_REGEX = Regex("""\bauto\b""")
    private val OFF_WORD_REGEX = Regex("""\boff\b""")
    private val ON_WORD_REGEX = Regex("""\bon\b""")

    private val NON_FLASH_KEYWORDS = listOf(
        "hdr",
        "macro",
        "beauty",
        "filter",
        "watermark",
        "grid",
        "timer",
        "countdown",
        "raw",
        "google lens",
        "lens",
        "live photo",
        "motion photo",
        "aspect",
        "ratio",
        "stabiliz",
        "steady",
        "night",
        "video",
        "shutter",
        "capture",
        "gallery",
        "thumbnail",
        "switch camera",
        "front camera",
        "rear camera",
        "selfie",
        "ai camera",
        "movie",
        "leica",
        "vibrant",
        "authentic",
    )

    private val FLASH_CONTAINER_HINTS = listOf(
        "expand",
        "extra",
        "top_config",
        "flash",
    )

    private fun normalize(labels: List<String>, viewId: String): String {
        val sb = StringBuilder()
        for (lbl in labels) {
            if (lbl.isNotBlank()) {
                sb.append(lbl).append(' ')
            }
        }
        if (viewId.isNotBlank()) {
            sb.append(viewId)
        }
        return sb.toString()
            .lowercase()
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(':', ' ')
            .replace(',', ' ')
            .replace('/', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun isXiaomiCamera(
        pkg: String?,
        manufacturer: String = "",
        brand: String = "",
    ): Boolean {
        val p = pkg.orEmpty().lowercase()
        if (p == "com.android.camera" || p == "com.miui.camera") {
            return true
        }
        val m = manufacturer.lowercase()
        val b = brand.lowercase()
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ||
            b.contains("xiaomi") || b.contains("redmi") || b.contains("poco")
    }

    fun parseFlashMode(labels: List<String>, viewId: String = ""): FlashMode {
        val text = normalize(labels, viewId)
        if (text.isEmpty()) return FlashMode.UNKNOWN
        return when {
            text.contains("torch") ||
                text.contains("fill light") ||
                text.contains("flashlight") ||
                text.contains("always on") ||
                text.contains("continuous") ||
                text.contains("screen light") -> FlashMode.TORCH
            text.contains("automatic") ||
                text.contains("autoflash") ||
                AUTO_WORD_REGEX.containsMatchIn(text) -> FlashMode.AUTO
            text.contains("turn off") ||
                text.contains("turn flash off") ||
                text.contains("flash off") ||
                text.contains("close flash") ||
                text.contains("disable flash") ||
                text.contains("no flash") ||
                OFF_WORD_REGEX.containsMatchIn(text) -> FlashMode.OFF
            text.contains("turn on") ||
                text.contains("turn flash on") ||
                text.contains("flash on") ||
                text.contains("force flash") ||
                text.contains("open flash") ||
                text.contains("enable flash") ||
                ON_WORD_REGEX.containsMatchIn(text) -> FlashMode.ON
            else -> FlashMode.UNKNOWN
        }
    }

    fun isNonFlashCameraControl(labels: List<String>, viewId: String = ""): Boolean {
        val text = normalize(labels, viewId)
        if (text.isEmpty()) return false
        if (text.contains("flash") || text.contains("torch") || text.contains("fill light")) {
            return false
        }
        return NON_FLASH_KEYWORDS.any { kw -> text.contains(kw) }
    }

    fun desiredFlashOn(beforeMode: FlashMode, lastKnownFlashOn: Boolean): Boolean = when (beforeMode) {
        FlashMode.ON, FlashMode.TORCH -> false
        FlashMode.OFF, FlashMode.AUTO -> true
        FlashMode.UNKNOWN -> !lastKnownFlashOn
    }

    private fun isValidFlashTrayModes(modes: Set<FlashMode>): Boolean {
        if (modes.size < 2) return false
        val hasOff = FlashMode.OFF in modes
        val hasOn = FlashMode.ON in modes
        val hasAuto = FlashMode.AUTO in modes
        val hasTorch = FlashMode.TORCH in modes
        return (hasOff && hasOn) ||
            (hasAuto && (hasOff || hasOn)) ||
            (hasTorch && (hasOff || hasOn))
    }

    private fun clusterByParentOrRow(
        items: List<FlashNodeCandidate>,
        rowToleranceY: Int,
    ): List<List<FlashNodeCandidate>> {
        if (items.isEmpty()) return emptyList()
        val visited = BooleanArray(items.size)
        val clusters = ArrayList<List<FlashNodeCandidate>>()

        for (i in items.indices) {
            if (visited[i]) continue
            val cluster = ArrayList<FlashNodeCandidate>()
            val queue = ArrayDeque<Int>()
            visited[i] = true
            queue.addLast(i)

            while (queue.isNotEmpty()) {
                val curIdx = queue.removeFirst()
                val cur = items[curIdx]
                cluster.add(cur)
                for (j in items.indices) {
                    if (visited[j]) continue
                    val other = items[j]
                    val sameParent = cur.parentKey.isNotEmpty() && cur.parentKey == other.parentKey
                    val sameRow = abs(cur.centerY - other.centerY) <= rowToleranceY
                    if (sameParent || sameRow) {
                        visited[j] = true
                        queue.addLast(j)
                    }
                }
            }
            clusters.add(cluster)
        }
        return clusters
    }

    fun findExpandedTrayCluster(
        candidates: List<FlashNodeCandidate>,
        originY: Int,
        rowTolerancePx: Int = 140,
    ): List<Pair<FlashNodeCandidate, FlashMode>> {
        val labeled = candidates.mapNotNull { cand ->
            if (!cand.isClickable) return@mapNotNull null
            if (isNonFlashCameraControl(cand.labels, cand.viewId)) return@mapNotNull null
            val mode = parseFlashMode(cand.labels, cand.viewId)
            if (mode == FlashMode.UNKNOWN) return@mapNotNull null
            cand to mode
        }
        if (labeled.size < 2) return emptyList()

        val modeById = labeled.associate { it.first.id to it.second }
        val clusters = clusterByParentOrRow(labeled.map { it.first }, rowToleranceY = 56)

        val validClusters = clusters.mapNotNull { group ->
            val pairs = group.mapNotNull { c -> modeById[c.id]?.let { c to it } }
            val distinctModes = pairs.map { it.second }.toSet()
            if (!isValidFlashTrayModes(distinctModes)) return@mapNotNull null
            val avgY = pairs.sumOf { it.first.centerY } / pairs.size
            val distY = abs(avgY - originY)
            if (distY > rowTolerancePx * 2) return@mapNotNull null
            val hasBothOnOff = (FlashMode.ON in distinctModes) && (FlashMode.OFF in distinctModes)
            val hasFlashMention = pairs.any { (c, _) ->
                val txt = normalize(c.labels, c.viewId)
                txt.contains("flash") || txt.contains("torch") || txt.contains("fill light")
            }
            Triple(pairs.sortedBy { it.first.centerX }, distY, (if (hasFlashMention) 2 else 0) + (if (hasBothOnOff) 1 else 0))
        }

        if (validClusters.isEmpty()) return emptyList()
        return validClusters
            .sortedWith(compareByDescending<Triple<List<Pair<FlashNodeCandidate, FlashMode>>, Int, Int>> { it.third }.thenBy { it.second })
            .first()
            .first
    }

    fun selectExpandedTrayTarget(
        candidates: List<FlashNodeCandidate>,
        desiredOn: Boolean,
        originY: Int,
        rowTolerancePx: Int = 140,
        isXiaomiHyperOs: Boolean = false,
    ): FlashNodeCandidate? {
        val wantMode = if (desiredOn) FlashMode.ON else FlashMode.OFF

        // Tier A: Semantic labeled tray (strictly picks ON or OFF — never AUTO or TORCH)
        val labeledCluster = findExpandedTrayCluster(candidates, originY, rowTolerancePx)
        if (labeledCluster.isNotEmpty()) {
            return labeledCluster.firstOrNull { it.second == wantMode }?.first
        }

        // Tier B: Positional fallback for unlabeled HyperOS/expandable icon trays
        val hasExpandHint = candidates.any { c ->
            val p = c.parentKey.lowercase()
            FLASH_CONTAINER_HINTS.any { hint -> p.contains(hint) }
        }
        if (!isXiaomiHyperOs && !hasExpandHint) {
            return null
        }

        val fresh = candidates.filter { cand ->
            cand.isClickable &&
                cand.isNewAfterTap &&
                abs(cand.centerY - originY) <= rowTolerancePx &&
                !isNonFlashCameraControl(cand.labels, cand.viewId)
        }
        if (fresh.size < 2) return null

        val groups = clusterByParentOrRow(fresh, rowToleranceY = 36)
            .filter { it.size in 2..4 }
        if (groups.isEmpty()) return null

        val chosen = groups
            .sortedWith(
                compareByDescending<List<FlashNodeCandidate>> { it.size }
                    .thenBy { group -> abs((group.sumOf { it.centerY } / group.size) - originY) },
            )
            .first()
            .sortedBy { it.centerX }

        return when (chosen.size) {
            // HyperOS 4 left-to-right order: [0]=Off, [1]=Auto, [2]=On, [3]=Torch
            3, 4 -> if (desiredOn) chosen[2] else chosen[0]
            2 -> if (desiredOn) chosen[1] else chosen[0]
            else -> null
        }
    }
}
