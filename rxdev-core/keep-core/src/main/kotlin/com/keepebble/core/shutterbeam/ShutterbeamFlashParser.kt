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

data class TraySelection(
    val target: FlashNodeCandidate,
    val trayItems: List<FlashNodeCandidate>,
    val pickedIndex: Int,
    val source: String,
)

/**
 * Pure Kotlin Flash state classifier and expanded-tray selector optimized for
 * Xiaomi HyperOS 4 Camera (`com.android.camera` / `com.miui.camera`) as well as
 * other stock Android cameras.
 *
 * Strictly exposes two target states: [FlashMode.OFF] and [FlashMode.ON].
 * Never targets [FlashMode.AUTO] ("Automatic") or [FlashMode.TORCH] ("Flashlight"/"Fill light").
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
        "cancel",
        "back",
        "dismiss",
        "collapse",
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
            // Check TORCH / Flashlight FIRST so phrases like "Flashlight on" or "Always on"
            // never misclassify as FlashMode.ON.
            text.contains("torch") ||
                text.contains("flashlight") ||
                text.contains("fill light") ||
                text.contains("always on") ||
                text.contains("stay on") ||
                text.contains("continuous") ||
                text.contains("constant") ||
                text.contains("lamp") ||
                text.contains("soft light") ||
                text.contains("video light") ||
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
        if (text == "close" || text.startsWith("close ") || text.endsWith(" close")) {
            return true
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
        sameRowTolerancePx: Int,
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
                    val sameRow = abs(cur.centerY - other.centerY) <= sameRowTolerancePx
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

    /**
     * Finds the expanded horizontal flash tray cluster near [originY], pulling in ALL
     * clickable row/sibling items (including partially-labeled `"Flash"` or unlabeled icons)
     * and deducing a single ambiguous `ON` or `OFF` item when the other modes are explicit.
     */
    fun findExpandedTrayCluster(
        candidates: List<FlashNodeCandidate>,
        originY: Int,
        rowTolerancePx: Int = 360,
        sameRowTolerancePx: Int = 72,
    ): List<Pair<FlashNodeCandidate, FlashMode>> {
        val eligible = candidates.filter { cand ->
            cand.isClickable && !isNonFlashCameraControl(cand.labels, cand.viewId)
        }
        val labeled = eligible.mapNotNull { cand ->
            val mode = parseFlashMode(cand.labels, cand.viewId)
            if (mode == FlashMode.UNKNOWN) null else cand to mode
        }
        if (labeled.size < 2) return emptyList()

        val modeById = labeled.associate { it.first.id to it.second }
        val clusters = clusterByParentOrRow(labeled.map { it.first }, sameRowTolerancePx = sameRowTolerancePx)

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
            val score = (if (hasFlashMention) 2 else 0) + (if (hasBothOnOff) 1 else 0)
            Triple(group, distY, score)
        }

        if (validClusters.isEmpty()) return emptyList()
        val bestLabeledGroup = validClusters
            .sortedWith(compareByDescending<Triple<List<FlashNodeCandidate>, Int, Int>> { it.third }.thenBy { it.second })
            .first()
            .first

        // Pull in ALL clickable siblings/same-row items belonging to the same tray (so partial-label
        // items like "Flash" or unlabeled icons stay in their exact left-to-right slots).
        val bestParents = bestLabeledGroup.map { it.parentKey }.filter { it.isNotEmpty() }.toSet()
        val bestAvgY = bestLabeledGroup.sumOf { it.centerY } / bestLabeledGroup.size
        val fullTray = eligible.filter { cand ->
            (cand.parentKey.isNotEmpty() && cand.parentKey in bestParents) ||
                abs(cand.centerY - bestAvgY) <= sameRowTolerancePx
        }.sortedBy { it.centerX }

        val mapped = fullTray.map { c -> c to (modeById[c.id] ?: FlashMode.UNKNOWN) }.toMutableList()
        val modes = mapped.map { it.second }.toSet()
        val unknownIndices = mapped.indices.filter { mapped[it].second == FlashMode.UNKNOWN }

        // Partial-label deduction: e.g. [Flash off, Automatic, Flash, Flashlight]
        if (unknownIndices.size == 1 && mapped.size in 3..4) {
            val uIdx = unknownIndices[0]
            if (FlashMode.OFF in modes && FlashMode.AUTO in modes && FlashMode.ON !in modes) {
                mapped[uIdx] = mapped[uIdx].first to FlashMode.ON
            } else if (FlashMode.AUTO in modes && FlashMode.ON in modes && FlashMode.OFF !in modes && uIdx == 0) {
                mapped[uIdx] = mapped[uIdx].first to FlashMode.OFF
            }
        }
        return mapped
    }

    fun selectExpandedTray(
        candidates: List<FlashNodeCandidate>,
        desiredOn: Boolean,
        originX: Int,
        originY: Int,
        rowTolerancePx: Int = 360,
        sameRowTolerancePx: Int = 72,
        isXiaomiHyperOs: Boolean = false,
        avoidCenterX: Int? = null,
    ): TraySelection? {
        val wantMode = if (desiredOn) FlashMode.ON else FlashMode.OFF

        // Tier A: Semantic + partial-label deduced tray (strictly ON or OFF — never AUTO or TORCH)
        val labeledCluster = findExpandedTrayCluster(
            candidates = candidates,
            originY = originY,
            rowTolerancePx = rowTolerancePx,
            sameRowTolerancePx = sameRowTolerancePx,
        )
        if (labeledCluster.isNotEmpty()) {
            val trayItems = labeledCluster.map { it.first }
            val matchIdx = labeledCluster.indexOfFirst { (cand, mode) ->
                mode == wantMode && (avoidCenterX == null || abs(cand.centerX - avoidCenterX) > 24)
            }
            if (matchIdx >= 0) {
                return TraySelection(
                    target = labeledCluster[matchIdx].first,
                    trayItems = trayItems,
                    pickedIndex = matchIdx,
                    source = "semantic",
                )
            }
            // If semantic tray matched known items with no matching wantMode and avoidCenterX is set,
            // only fall back to the non-avoided OFF/ON candidate if one exists (never AUTO/TORCH).
            return null
        }

        // Tier B: Complete-row positional fallback (does NOT drop index 0 when Off reuses collapsed rect!)
        val eligible = candidates.filter { cand ->
            cand.isClickable &&
                abs(cand.centerY - originY) <= rowTolerancePx &&
                !isNonFlashCameraControl(cand.labels, cand.viewId)
        }
        if (eligible.size < 2) return null

        val groups = clusterByParentOrRow(eligible, sameRowTolerancePx = sameRowTolerancePx)
            .filter { group ->
                if (group.size !in 2..4) return@filter false
                val hasNew = group.any { it.isNewAfterTap }
                val hasHint = group.any { c ->
                    val p = c.parentKey.lowercase()
                    FLASH_CONTAINER_HINTS.any { hint -> p.contains(hint) }
                }
                val coversOrigin = group.any { c ->
                    abs(c.centerX - originX) <= sameRowTolerancePx * 2 &&
                        abs(c.centerY - originY) <= sameRowTolerancePx * 2
                }
                (isXiaomiHyperOs && (hasNew || hasHint)) || (hasHint && hasNew) || (isXiaomiHyperOs && coversOrigin && hasNew)
            }
        if (groups.isEmpty()) return null

        val chosen = groups
            .sortedWith(
                compareByDescending<List<FlashNodeCandidate>> { group -> if (group.any { it.isNewAfterTap }) 1 else 0 }
                    .thenByDescending { group -> group.size }
                    .thenBy { group -> abs((group.sumOf { it.centerY } / group.size) - originY) },
            )
            .first()
            .sortedBy { it.centerX }

        val targetIdx = if (avoidCenterX != null) {
            if (!desiredOn) {
                0
            } else {
                // Corrective retry after hitting Torch/Auto: pick the item immediately LEFT of avoidCenterX
                val avoidedIdx = chosen.indexOfFirst { abs(it.centerX - avoidCenterX) <= 24 }
                when {
                    avoidedIdx >= 2 -> avoidedIdx - 1
                    chosen.size >= 3 -> 2
                    chosen.size == 2 -> 1
                    else -> return null
                }
            }
        } else {
            when (chosen.size) {
                // HyperOS 4 left-to-right order: [0]=Off, [1]=Auto, [2]=On, [3]=Torch
                3, 4 -> if (desiredOn) 2 else 0
                2 -> if (desiredOn) 1 else 0
                else -> return null
            }
        }

        if (avoidCenterX != null && abs(chosen[targetIdx].centerX - avoidCenterX) <= 24) {
            return null
        }

        return TraySelection(
            target = chosen[targetIdx],
            trayItems = chosen,
            pickedIndex = targetIdx,
            source = if (avoidCenterX != null) "positional-retry" else "positional",
        )
    }

    fun selectExpandedTrayTarget(
        candidates: List<FlashNodeCandidate>,
        desiredOn: Boolean,
        originX: Int = 0,
        originY: Int,
        rowTolerancePx: Int = 360,
        sameRowTolerancePx: Int = 72,
        isXiaomiHyperOs: Boolean = false,
        avoidCenterX: Int? = null,
    ): FlashNodeCandidate? = selectExpandedTray(
        candidates = candidates,
        desiredOn = desiredOn,
        originX = originX,
        originY = originY,
        rowTolerancePx = rowTolerancePx,
        sameRowTolerancePx = sameRowTolerancePx,
        isXiaomiHyperOs = isXiaomiHyperOs,
        avoidCenterX = avoidCenterX,
    )?.target
}
