package com.keepebble.core.clairvoyance

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Shared AppMessage protocol, geo math, icon mapping, and speed-range logic for Clairvoyance
 * (Skyrim-inspired real-world HUD compass targeting Pebble Time 2 / emery).
 */
object ClairvoyanceProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("a16c4032-9d5f-4b8c-9e70-3f0c5b9d4003")

    // AppMessage keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_DECLINATION: UInt = 2u
    const val KEY_RANGE_M: UInt = 3u
    const val KEY_SPEED_TIER: UInt = 4u
    const val KEY_HEADING_MODE: UInt = 5u
    const val KEY_PHONE_HEADING: UInt = 6u
    const val KEY_POI_BATCH: UInt = 7u
    const val KEY_STATUS: UInt = 8u
    const val KEY_TEXT: UInt = 9u
    const val KEY_MAX_POIS: UInt = 10u
    const val KEY_POI_INDEX: UInt = 11u
    const val KEY_BATCH_APPEND: UInt = 12u
    const val KEY_KEEP_BACKLIGHT: UInt = 13u
    const val KEY_QUEST_BATCH: UInt = 14u
    const val KEY_QUEST_INDEX: UInt = 15u
    const val KEY_XP_TOTAL: UInt = 16u
    const val KEY_XP_LEVEL: UInt = 17u
    const val KEY_XP_GAIN: UInt = 18u
    const val KEY_QUEST_IMPORTANCE: UInt = 19u
    const val KEY_QUEST_FLAGS: UInt = 20u
    const val KEY_QUEST_DUE: UInt = 21u
    const val KEY_QUEST_LOC: UInt = 22u

    // Watch -> Phone opcodes
    const val MSG_W2P_START: UByte = 1u
    const val MSG_W2P_REFRESH: UByte = 2u
    const val MSG_W2P_STOP: UByte = 3u
    const val MSG_W2P_SET_RANGE: UByte = 4u
    const val MSG_W2P_SET_DEST: UByte = 5u
    const val MSG_W2P_CLEAR_DEST: UByte = 6u
    const val MSG_W2P_FIND_NEW: UByte = 7u
    const val MSG_W2P_SET_MAX_POIS: UByte = 8u
    const val MSG_W2P_SAVE_PARKING: UByte = 9u
    const val MSG_W2P_SET_HEADING_MODE: UByte = 10u
    const val MSG_W2P_SET_ACTIVE_QUEST: UByte = 11u
    const val MSG_W2P_COMPLETE_QUEST: UByte = 12u
    const val MSG_W2P_CONSULT_ORACLE: UByte = 13u
    const val MSG_W2P_ACCEPT_ORACLE: UByte = 14u
    const val MSG_W2P_VOICE_QUEST: UByte = 15u
    const val MSG_W2P_CONFIRM_VOICE_QUEST: UByte = 16u
    const val MSG_W2P_DISMISS_ORACLE: UByte = 17u
    const val MSG_W2P_ABANDON_QUEST: UByte = 18u
    const val MSG_W2P_COMPASS_CALIB: UByte = 19u

    const val PHONE_HEADING_CALIB_FLAG: Int = 0x8000

    // Phone -> Watch opcodes
    const val MSG_P2W_POI_BATCH: UByte = 10u
    const val MSG_P2W_STATE: UByte = 11u
    const val MSG_P2W_HEADING: UByte = 12u
    const val MSG_P2W_STATUS: UByte = 13u
    const val MSG_P2W_QUEST_BATCH: UByte = 14u
    const val MSG_P2W_XP_STATE: UByte = 15u
    const val MSG_P2W_XP_AWARDED: UByte = 16u
    const val MSG_P2W_ORACLE_ITEM: UByte = 17u
    const val MSG_P2W_VOICE_PREVIEW: UByte = 18u

    // Quest summary bitmask flags
    const val QUEST_FLAG_ACTIVE: Int = 0x01
    const val QUEST_FLAG_HAS_LOC: Int = 0x02
    const val QUEST_FLAG_AT_LOCATION: Int = 0x04
    const val QUEST_FLAG_IS_HOME: Int = 0x08
    const val QUEST_FLAG_OVERDUE: Int = 0x10
    const val QUEST_FLAG_TEMP: Int = 0x20

    const val MAX_QUESTS_PROTOCOL = 24
    const val MAX_QUEST_TITLE_BYTES = 40
    const val MAX_QUEST_DUE_BYTES = 18
    const val MAX_QUEST_LOC_BYTES = 24

    data class QuestSummary(
        val id: String,
        val title: String,
        val dueLabel: String,
        val locationLabel: String,
        val importance: Int = 2,
        val isActive: Boolean = false,
        val hasLocation: Boolean = false,
        val atLocation: Boolean = true,
        val isHome: Boolean = false,
        val isOverdue: Boolean = false,
        val isTemporary: Boolean = false,
    )

    data class XpLevelProgress(
        val level: Int,
        val xpInLevel: Int,
        val xpForNextLevel: Int,
        val totalXp: Int,
    )

    fun xpForImportance(importance: Int): Int {
        val clamped = importance.coerceIn(1, 5)
        return 100 * clamped * clamped
    }

    /** Progressive XP requirement where each level needs strictly more XP than the last. */
    fun xpRequiredForLevel(level: Int): Int = 500 * level.coerceAtLeast(1)

    fun computeLevelProgress(totalXp: Int): XpLevelProgress {
        var remaining = totalXp.coerceAtLeast(0)
        var lvl = 1
        while (remaining >= xpRequiredForLevel(lvl)) {
            remaining -= xpRequiredForLevel(lvl)
            lvl++
        }
        return XpLevelProgress(
            level = lvl,
            xpInLevel = remaining,
            xpForNextLevel = xpRequiredForLevel(lvl),
            totalXp = totalXp.coerceAtLeast(0),
        )
    }

    /**
     * Packs quests into compact binary chunks <= [maxBytesPerChunk].
     * Record: `[flags:u8][importance:u8][titleLen:u8][dueLen:u8][locLen:u8][title][due][loc]`
     */
    fun packQuestBatches(
        quests: List<QuestSummary>,
        maxBytesPerChunk: Int = 920,
    ): List<ByteArray> {
        val capped = quests.take(MAX_QUESTS_PROTOCOL)
        if (capped.isEmpty()) return listOf(byteArrayOf(0))
        val chunks = ArrayList<ByteArray>()
        val records = ArrayList<ByteArray>(capped.size)
        var used = 1
        fun flush() {
            if (records.isEmpty()) return
            val out = ByteArrayOutputStream(used)
            out.write(records.size and 0xFF)
            records.forEach { out.write(it) }
            chunks.add(out.toByteArray())
            records.clear()
            used = 1
        }
        for (q in capped) {
            val t = q.title.trim().ifEmpty { "Quest" }.toByteArray(Charsets.UTF_8).let {
                if (it.size > MAX_QUEST_TITLE_BYTES) it.copyOf(MAX_QUEST_TITLE_BYTES) else it
            }
            val d = q.dueLabel.trim().toByteArray(Charsets.UTF_8).let {
                if (it.size > MAX_QUEST_DUE_BYTES) it.copyOf(MAX_QUEST_DUE_BYTES) else it
            }
            val l = q.locationLabel.trim().toByteArray(Charsets.UTF_8).let {
                if (it.size > MAX_QUEST_LOC_BYTES) it.copyOf(MAX_QUEST_LOC_BYTES) else it
            }
            val flags = (if (q.isActive) QUEST_FLAG_ACTIVE else 0) or
                (if (q.hasLocation) QUEST_FLAG_HAS_LOC else 0) or
                (if (q.atLocation) QUEST_FLAG_AT_LOCATION else 0) or
                (if (q.isHome) QUEST_FLAG_IS_HOME else 0) or
                (if (q.isOverdue) QUEST_FLAG_OVERDUE else 0) or
                (if (q.isTemporary) QUEST_FLAG_TEMP else 0)
            val rec = ByteArray(5 + t.size + d.size + l.size)
            rec[0] = flags.toByte()
            rec[1] = q.importance.coerceIn(1, 5).toByte()
            rec[2] = t.size.toByte()
            rec[3] = d.size.toByte()
            rec[4] = l.size.toByte()
            System.arraycopy(t, 0, rec, 5, t.size)
            System.arraycopy(d, 0, rec, 5 + t.size, d.size)
            System.arraycopy(l, 0, rec, 5 + t.size + d.size, l.size)
            if (used + rec.size > maxBytesPerChunk && records.isNotEmpty()) flush()
            if (1 + rec.size <= maxBytesPerChunk) {
                records.add(rec)
                used += rec.size
            }
        }
        flush()
        return if (chunks.isEmpty()) listOf(byteArrayOf(0)) else chunks
    }

    // Heading modes
    const val HEADING_WATCH: UByte = 0u
    const val HEADING_AUTO_CAR: UByte = 1u
    const val HEADING_PHONE: UByte = 2u

    // Status codes
    const val STATUS_READY: UByte = 0u
    const val STATUS_SEARCHING: UByte = 1u
    const val STATUS_NEEDS_PERMISSION: UByte = 2u
    const val STATUS_NEEDS_API_KEY: UByte = 3u
    const val STATUS_ERROR: UByte = 4u

    const val ICON_QUEST_MARKER = 0
    const val ICON_PARKING_CAR = 1
    const val ICON_HOME = 24
    const val ICON_DEFAULT_LANDMARK = 63
    const val POI_FLAG_DESTINATION = 0x80
    const val POI_FLAG_PARKING = 0x40
    const val POI_FLAG_HOME = 0x20
    const val PARKING_POI_ID = "saved_parking_location"
    const val HOME_POI_ID = "saved_home_location"

    const val MAX_POIS_PROTOCOL = 64
    const val MAX_POI_NAME_BYTES = 36
    const val MAX_BATCH_BYTES = 1024

    enum class PoiCategory(
        val id: String,
        val displayName: String,
        val examples: String,
    ) {
        FOOD("food", "Food & Drink", "Restaurants, cafes, fast food, bars"),
        FUEL("fuel", "Gas & Auto", "Gas stations, EV chargers, auto care"),
        STORES("stores", "Stores & Shopping", "Groceries, pharmacies, retail, malls"),
        LODGING("lodging", "Hotels & Lodging", "Hotels, motels, resorts"),
        ENTERTAINMENT("entertainment", "Parks & Fun", "Parks, movies, gyms, museums, trails"),
        SERVICES("services", "Services & Transit", "Banks, hospitals, parking, transit"),
        CIVIC_OTHER("civic", "Civic, Worship & Other", "Churches, cemeteries, schools, gov"),
        ;

        companion object {
            val DEFAULT_ORDER: List<PoiCategory> = entries

            fun fromId(id: String): PoiCategory? = entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
        }
    }

    const val DEFAULT_SEARCH_RADIUS_M = 800

    data class NearbyPoi(
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double,
        val iconId: Int,
        val bearingDeg: Int,
        val distanceMeters: Int,
        val primaryType: String = "",
        val category: PoiCategory = PoiCategory.CIVIC_OTHER,
        val priorityRank: Int = 6,
        val isDestination: Boolean = false,
        val isParking: Boolean = false,
        val isHome: Boolean = false,
    )

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val METERS_PER_FOOT = 0.3048
    private const val METERS_PER_MILE = 1609.344
    private const val QUARTER_MILE_METERS = 402 // ~1320 ft

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = lat1 * PI / 180.0
        val phi2 = lat2 * PI / 180.0
        val dPhi = (lat2 - lat1) * PI / 180.0
        val dLambda = (lon2 - lon1) * PI / 180.0

        val sinHalfPhi = sin(dPhi / 2.0)
        val sinHalfLambda = sin(dLambda / 2.0)
        val a = sinHalfPhi * sinHalfPhi + cos(phi1) * cos(phi2) * sinHalfLambda * sinHalfLambda
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return EARTH_RADIUS_METERS * c
    }

    fun initialBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = lat1 * PI / 180.0
        val phi2 = lat2 * PI / 180.0
        val dLambda = (lon2 - lon1) * PI / 180.0
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        val theta = atan2(y, x) * 180.0 / PI
        return ((theta % 360.0) + 360.0) % 360.0
    }

    fun formatDistanceImperial(meters: Int): String {
        val safeM = meters.coerceAtLeast(0)
        if (safeM < QUARTER_MILE_METERS) {
            val rawFeet = (safeM / METERS_PER_FOOT).roundToInt()
            val rounded = when {
                rawFeet < 10 -> rawFeet.coerceAtLeast(5)
                rawFeet < 100 -> ((rawFeet + 2) / 5) * 5
                else -> ((rawFeet + 5) / 10) * 10
            }
            return "$rounded ft"
        }
        val miles = safeM / METERS_PER_MILE
        return String.format(Locale.US, "%.1f mi", miles)
    }

    fun maxRangeFractionForRank(rank: Int): Double = when (rank.coerceIn(0, 6)) {
        0 -> 1.00
        1 -> 0.90
        2 -> 0.80
        3 -> 0.65
        4 -> 0.50
        5 -> 0.35
        else -> 0.20
    }

    fun classifyCategory(
        primaryType: String?,
        types: List<String> = emptyList(),
        iconId: Int = -1,
    ): PoiCategory {
        val tokens = buildList {
            if (!primaryType.isNullOrBlank()) add(primaryType.lowercase(Locale.US))
            for (t in types) {
                if (t.isNotBlank()) add(t.lowercase(Locale.US))
            }
        }
        for (t in tokens) {
            when {
                t.contains("restaurant") || t.contains("food") || t.contains("pizza") ||
                    t.contains("burger") || t.contains("cafe") || t.contains("coffee") ||
                    t.contains("tea") || t.contains("bar") || t.contains("pub") ||
                    t.contains("bakery") || t.contains("ice_cream") || t.contains("dessert") ||
                    t.contains("breakfast") || t.contains("brunch") || t.contains("diner") ||
                    t.contains("winery") || t.contains("brewery") || t.contains("takeaway") ||
                    t.contains("delivery") -> return PoiCategory.FOOD
                t.contains("gas") || t.contains("fuel") || t.contains("charging") ||
                    t.contains("car_wash") || t.contains("car_repair") || t.contains("mechanic") ||
                    t.contains("auto_parts") -> return PoiCategory.FUEL
                t.contains("supermarket") || t.contains("grocery") || t.contains("convenience") ||
                    t.contains("pharmacy") || t.contains("drugstore") || t.contains("store") ||
                    t.contains("shop") || t.contains("mall") || t.contains("market") ||
                    t.contains("clothing") || t.contains("apparel") || t.contains("shoe") ||
                    t.contains("hardware") || t.contains("book_store") || t.contains("pet_store") ->
                    return PoiCategory.STORES
                t.contains("hotel") || t.contains("motel") || t.contains("lodging") ||
                    t.contains("resort") || t.contains("bed_and_breakfast") || t.contains("hostel") ->
                    return PoiCategory.LODGING
                t.contains("park") || t.contains("museum") || t.contains("gallery") ||
                    t.contains("movie") || t.contains("cinema") || t.contains("amusement") ||
                    t.contains("theme_park") || t.contains("gym") || t.contains("fitness") ||
                    t.contains("stadium") || t.contains("arena") || t.contains("bowling") ||
                    t.contains("pool") || t.contains("swim") || t.contains("beach") ||
                    t.contains("camp") || t.contains("hik") || t.contains("trail") ||
                    t.contains("night_club") || t.contains("concert") || t.contains("theater") ||
                    t.contains("tourist_attraction") -> return PoiCategory.ENTERTAINMENT
                t.contains("bank") || t.contains("atm") || t.contains("hospital") ||
                    t.contains("clinic") || t.contains("doctor") || t.contains("dentist") ||
                    t.contains("parking") || t.contains("airport") || t.contains("train") ||
                    t.contains("subway") || t.contains("rail") || t.contains("bus") ||
                    t.contains("transit") || t.contains("ferry") || t.contains("marina") ||
                    t.contains("post_office") || t.contains("police") || t.contains("fire_station") ||
                    t.contains("laundry") || t.contains("hair") || t.contains("barber") ||
                    t.contains("beauty") || t.contains("spa") || t.contains("car_rental") ||
                    t.contains("car_dealer") || t.contains("library") -> return PoiCategory.SERVICES
                t.contains("church") || t.contains("worship") || t.contains("mosque") ||
                    t.contains("temple") || t.contains("synagogue") || t.contains("cemetery") ||
                    t.contains("grave_yard") || t.contains("funeral") || t.contains("school") ||
                    t.contains("university") || t.contains("college") || t.contains("courthouse") ||
                    t.contains("government") -> return PoiCategory.CIVIC_OTHER
            }
        }
        return when (iconId) {
            in 2..8, in 40..42 -> PoiCategory.FOOD
            28, 30, 35, 37 -> PoiCategory.FUEL
            18, 19, 21, 23, 24, 25, 26, 38, 56 -> PoiCategory.STORES
            27 -> PoiCategory.LODGING
            9, 10, 11, 12, 13, 14, 15, 17, 53, 54, 55, 57, 58, 59, 60 -> PoiCategory.ENTERTAINMENT
            16, 20, 22, 29, 31, 32, 33, 36, 39, 43, 44, 45, 46, 48, 49, 50, 51, 52 -> PoiCategory.SERVICES
            else -> PoiCategory.CIVIC_OTHER
        }
    }

    fun selectPrioritizedPois(
        candidates: List<NearbyPoi>,
        maxPois: Int,
        rangeMeters: Int,
        priorityOrder: List<PoiCategory> = PoiCategory.DEFAULT_ORDER,
        destination: NearbyPoi? = null,
        parking: NearbyPoi? = null,
        excludedIds: Set<String> = emptySet(),
        home: NearbyPoi? = null,
    ): List<NearbyPoi> {
        val cap = maxPois.coerceIn(0, MAX_POIS_PROTOCOL)
        if (cap == 0) return emptyList()

        val safeRange = rangeMeters.coerceAtLeast(100)
        val sameDestAndParking = destination != null && parking != null && (
            destination.isParking ||
                destination.id == PARKING_POI_ID ||
                haversineMeters(destination.lat, destination.lon, parking.lat, parking.lon) <= 20.0
            )
        val sameDestAndHome = destination != null && home != null && !sameDestAndParking && (
            destination.isHome ||
                destination.id == HOME_POI_ID ||
                ((destination.lat != 0.0 || destination.lon != 0.0) &&
                    (home.lat != 0.0 || home.lon != 0.0) &&
                    haversineMeters(destination.lat, destination.lon, home.lat, home.lon) <= 20.0)
            )
        val sameParkingAndHome = parking != null && home != null && (
            (parking.lat != 0.0 || parking.lon != 0.0) &&
                (home.lat != 0.0 || home.lon != 0.0) &&
                haversineMeters(parking.lat, parking.lon, home.lat, home.lon) <= 20.0
            )

        val destEntry = destination?.let { d ->
            val resolvedIsParking = sameDestAndParking || d.isParking
            val resolvedIsHome = !resolvedIsParking && (sameDestAndHome || d.isHome)
            val resolvedIcon = when {
                resolvedIsParking -> ICON_PARKING_CAR
                resolvedIsHome -> ICON_HOME
                d.iconId in 2..63 -> d.iconId
                else -> ICON_QUEST_MARKER
            }
            val resolvedName = when {
                resolvedIsParking -> "Parked Car"
                resolvedIsHome -> d.name.trim().ifEmpty { "Home" }
                else -> d.name.trim().ifEmpty { "Destination" }
            }
            d.copy(
                name = resolvedName,
                iconId = resolvedIcon,
                priorityRank = 0,
                isDestination = true,
                isParking = resolvedIsParking,
                isHome = resolvedIsHome,
            )
        }

        val parkingEntry = if (parking != null && !sameDestAndParking) {
            parking.copy(
                id = PARKING_POI_ID,
                name = parking.name.trim().ifEmpty { "Parked Car" },
                iconId = ICON_PARKING_CAR,
                priorityRank = 0,
                isDestination = false,
                isParking = true,
                isHome = false,
            )
        } else {
            null
        }

        val homeEntry = if (home != null && !sameDestAndHome && !sameParkingAndHome) {
            home.copy(
                id = HOME_POI_ID,
                name = home.name.trim().ifEmpty { "Home" },
                iconId = ICON_HOME,
                priorityRank = 0,
                isDestination = false,
                isParking = false,
                isHome = true,
            )
        } else {
            null
        }

        val specialEntries = listOfNotNull(destEntry, parkingEntry, homeEntry)
        val remainingCap = cap
        if (candidates.isEmpty()) {
            return specialEntries
        }

        val rankLookup = priorityOrder.withIndex().associate { it.value to it.index }
        val normalized = candidates
            .asSequence()
            .filter { !it.isDestination && !it.isParking && !it.isHome }
            .filter { cand -> excludedIds.isEmpty() || cand.id !in excludedIds }
            .filter { cand ->
                if (destEntry != null) {
                    if (cand.id.isNotBlank() && cand.id == destEntry.id) return@filter false
                    if (destEntry.lat != 0.0 || destEntry.lon != 0.0) {
                        if (haversineMeters(cand.lat, cand.lon, destEntry.lat, destEntry.lon) <= 20.0) {
                            return@filter false
                        }
                    }
                }
                if (homeEntry != null) {
                    if (cand.id.isNotBlank() && cand.id == homeEntry.id) return@filter false
                    if (homeEntry.lat != 0.0 || homeEntry.lon != 0.0) {
                        if (haversineMeters(cand.lat, cand.lon, homeEntry.lat, homeEntry.lon) <= 20.0) {
                            return@filter false
                        }
                    }
                }
                true
            }
            .distinctBy { it.id.ifBlank { "${it.name}:${it.lat}:${it.lon}" } }
            .map { poi ->
                val safeIcon = if (poi.iconId == ICON_QUEST_MARKER || poi.iconId == ICON_PARKING_CAR) {
                    ICON_DEFAULT_LANDMARK
                } else {
                    poi.iconId.coerceIn(2, 63)
                }
                val cat = if (poi.primaryType.isNotBlank()) classifyCategory(poi.primaryType, emptyList(), safeIcon) else poi.category
                val rank = (rankLookup[cat] ?: 6).coerceIn(0, 6)
                poi.copy(
                    iconId = safeIcon,
                    category = cat,
                    priorityRank = rank,
                    isDestination = false,
                    isParking = false,
                )
            }
            .toList()

        val preferred = normalized.filter { poi ->
            val allowedDist = (safeRange * maxRangeFractionForRank(poi.priorityRank)).roundToInt().coerceAtLeast(100)
            poi.distanceMeters <= allowedDist
        }

        val picked = ArrayList<NearbyPoi>(remainingCap)
        val pickedIds = HashSet<String>(remainingCap)

        // Distribute preferred picks across 12 compass sectors so all directions stay populated
        val sectorBuckets = Array<ArrayDeque<NearbyPoi>>(12) { ArrayDeque() }
        preferred.sortedBy { poi ->
            val normDist = (poi.distanceMeters.toDouble() / safeRange.toDouble()).coerceIn(0.0, 2.0)
            poi.priorityRank * 1.15 + normDist
        }.forEach { poi ->
            val sec = ((poi.bearingDeg % 360 + 360) % 360) / 30
            sectorBuckets[sec].addLast(poi)
        }
        while (picked.size < remainingCap) {
            var addedAny = false
            for (sec in 0 until 12) {
                if (picked.size >= remainingCap) break
                val q = sectorBuckets[sec]
                while (q.isNotEmpty()) {
                    val cand = q.removeFirst()
                    if (pickedIds.add(cand.id)) {
                        picked.add(cand)
                        addedAny = true
                        break
                    }
                }
            }
            if (!addedAny) break
        }

        // Backfill from high/medium-priority candidates (ranks 0..4) anywhere inside full range
        // while keeping bottom-priority items (e.g. churches/cemeteries, rank >= 5) strictly closeby.
        if (picked.size < remainingCap) {
            val overflow = normalized
                .asSequence()
                .filter {
                    it.distanceMeters <= safeRange &&
                        it.priorityRank <= 4 &&
                        !pickedIds.contains(it.id)
                }
                .sortedWith(
                    compareBy<NearbyPoi> { it.priorityRank }
                        .thenBy { it.distanceMeters },
                )
                .toList()
            for (cand in overflow) {
                if (picked.size >= remainingCap) break
                if (pickedIds.add(cand.id)) {
                    picked.add(cand)
                }
            }
        }

        return specialEntries + picked
    }

    fun selectRandomPois(
        candidates: List<NearbyPoi>,
        maxPois: Int,
        random: Random = Random.Default,
    ): List<NearbyPoi> {
        val cap = maxPois.coerceIn(0, MAX_POIS_PROTOCOL)
        if (cap == 0 || candidates.isEmpty()) return emptyList()
        val deduped = candidates.distinctBy { it.id.ifBlank { "${it.name}:${it.lat}:${it.lon}" } }
        if (deduped.size <= cap) return deduped
        return deduped.shuffled(random).take(cap)
    }

    fun recalculateRelative(
        pois: List<NearbyPoi>,
        userLat: Double,
        userLon: Double,
    ): List<NearbyPoi> = pois.map { poi ->
        val dist = haversineMeters(userLat, userLon, poi.lat, poi.lon).roundToInt().coerceIn(0, 65535)
        val bearing = initialBearingDeg(userLat, userLon, poi.lat, poi.lon).roundToInt().mod(360)
        poi.copy(distanceMeters = dist, bearingDeg = bearing)
    }

    /**
     * Packs up to 64 POIs cleanly into one or more binary AppMessage byte-array chunks
     * (each at most [maxBytesPerChunk] bytes). Always returns at least 1 chunk (`[0]` when empty).
     */
    fun packPoiBatches(
        pois: List<NearbyPoi>,
        maxBytesPerChunk: Int = MAX_BATCH_BYTES,
    ): List<ByteArray> {
        val capped = pois.take(MAX_POIS_PROTOCOL)
        if (capped.isEmpty()) {
            return listOf(byteArrayOf(0))
        }
        val chunks = ArrayList<ByteArray>()
        val records = ArrayList<ByteArray>(capped.size)
        var usedBytes = 1

        fun flushChunk() {
            if (records.isEmpty()) return
            val out = ByteArrayOutputStream(usedBytes)
            out.write(records.size and 0xFF)
            for (rec in records) {
                out.write(rec)
            }
            chunks.add(out.toByteArray())
            records.clear()
            usedBytes = 1
        }

        for (poi in capped) {
            val rec = encodePoiRecord(poi)
            if (usedBytes + rec.size > maxBytesPerChunk && records.isNotEmpty()) {
                flushChunk()
            }
            if (1 + rec.size <= maxBytesPerChunk) {
                records.add(rec)
                usedBytes += rec.size
            }
        }
        flushChunk()
        return if (chunks.isEmpty()) listOf(byteArrayOf(0)) else chunks
    }

    /**
     * Packs up to 64 POIs cleanly into a compact binary AppMessage byte array:
     * `[count:uint8]`, then `[bearing:uint16LE, distM:uint16LE, iconId:uint8, meta:uint8, nameLen:uint8, utf8...]`.
     * `meta`: bit 7 = destination flag (`0x80`), bit 6 = parking flag (`0x40`), lower 4 bits = priorityRank (`0..6`).
     */
    fun packPoiBatch(pois: List<NearbyPoi>, maxBytes: Int = MAX_BATCH_BYTES): ByteArray {
        val capped = pois.take(MAX_POIS_PROTOCOL)
        val records = ArrayList<ByteArray>(capped.size)
        var usedBytes = 1

        for (poi in capped) {
            val rec = encodePoiRecord(poi)
            if (usedBytes + rec.size > maxBytes) break
            records.add(rec)
            usedBytes += rec.size
        }

        val out = ByteArrayOutputStream(usedBytes)
        out.write(records.size and 0xFF)
        for (rec in records) {
            out.write(rec)
        }
        return out.toByteArray()
    }

    private fun encodePoiRecord(poi: NearbyPoi): ByteArray {
        val defaultLabel = when {
            poi.isParking -> "Parked Car"
            poi.isHome -> "Home"
            poi.isDestination -> "Destination"
            else -> "Unknown"
        }
        val cleanName = truncateUtf8(poi.name.trim().ifEmpty { defaultLabel }, MAX_POI_NAME_BYTES)
        val nameBytes = cleanName.toByteArray(Charsets.UTF_8)
        val recordLen = 7 + nameBytes.size

        val bearing = poi.bearingDeg.mod(360)
        val dist = poi.distanceMeters.coerceIn(0, 65535)
        val iconId = when {
            poi.isParking -> ICON_PARKING_CAR
            poi.isHome -> ICON_HOME
            poi.isDestination -> if (poi.iconId == ICON_PARKING_CAR || poi.iconId !in 0..63) ICON_QUEST_MARKER else poi.iconId
            poi.iconId == ICON_QUEST_MARKER || poi.iconId == ICON_PARKING_CAR -> ICON_DEFAULT_LANDMARK
            else -> poi.iconId.coerceIn(2, 63)
        }
        val meta = (poi.priorityRank.coerceIn(0, 15)) or
            (if (poi.isDestination) POI_FLAG_DESTINATION else 0) or
            (if (poi.isParking) POI_FLAG_PARKING else 0) or
            (if (poi.isHome) POI_FLAG_HOME else 0)

        val rec = ByteArray(recordLen)
        rec[0] = (bearing and 0xFF).toByte()
        rec[1] = ((bearing ushr 8) and 0xFF).toByte()
        rec[2] = (dist and 0xFF).toByte()
        rec[3] = ((dist ushr 8) and 0xFF).toByte()
        rec[4] = (iconId and 0xFF).toByte()
        rec[5] = (meta and 0xFF).toByte()
        rec[6] = (nameBytes.size and 0xFF).toByte()
        System.arraycopy(nameBytes, 0, rec, 7, nameBytes.size)
        return rec
    }

    fun unpackPoiBatch(bytes: ByteArray): List<NearbyPoi> {
        if (bytes.isEmpty()) return emptyList()
        val count = bytes[0].toInt() and 0xFF
        val out = ArrayList<NearbyPoi>(count)
        var pos = 1
        for (i in 0 until count) {
            if (pos + 7 > bytes.size) break
            val bearing = (bytes[pos].toInt() and 0xFF) or ((bytes[pos + 1].toInt() and 0xFF) shl 8)
            val dist = (bytes[pos + 2].toInt() and 0xFF) or ((bytes[pos + 3].toInt() and 0xFF) shl 8)
            val iconId = bytes[pos + 4].toInt() and 0xFF
            val meta = bytes[pos + 5].toInt() and 0xFF
            val nameLen = bytes[pos + 6].toInt() and 0xFF
            pos += 7
            if (pos + nameLen > bytes.size) break
            val name = String(bytes, pos, nameLen, Charsets.UTF_8)
            pos += nameLen
            val isDest = (meta and POI_FLAG_DESTINATION) != 0
            val isPark = (meta and POI_FLAG_PARKING) != 0
            val isHome = (meta and POI_FLAG_HOME) != 0
            val rank = meta and 0x0F
            val resolvedIcon = when {
                isPark -> ICON_PARKING_CAR
                isHome -> ICON_HOME
                isDest -> if (iconId == ICON_PARKING_CAR || iconId >= 64) ICON_QUEST_MARKER else iconId
                iconId == ICON_QUEST_MARKER || iconId == ICON_PARKING_CAR || iconId >= 64 -> ICON_DEFAULT_LANDMARK
                else -> iconId
            }
            out.add(
                NearbyPoi(
                    id = "unpacked_$i",
                    name = name,
                    lat = 0.0,
                    lon = 0.0,
                    iconId = resolvedIcon,
                    bearingDeg = bearing,
                    distanceMeters = dist,
                    priorityRank = rank,
                    isDestination = isDest,
                    isParking = isPark,
                    isHome = isHome,
                ),
            )
        }
        return out
    }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        val raw = text.toByteArray(Charsets.UTF_8)
        if (raw.size <= maxBytes) return text
        val sb = StringBuilder()
        var count = 0
        for (ch in text) {
            val len = ch.toString().toByteArray(Charsets.UTF_8).size
            if (count + len > maxBytes) break
            sb.append(ch)
            count += len
        }
        return sb.toString()
    }

    /**
     * Maps Google Places API (New) `primaryType` / `types` (or OSM tag strings) to
     * exact 0..63 indices inside `clairvoyance-app/resources/images/poi_atlas.png` (8x8 grid).
     */
    fun mapGooglePlaceTypeToIconId(
        primaryType: String?,
        types: List<String> = emptyList(),
    ): Int {
        val candidates = buildList {
            if (!primaryType.isNullOrBlank()) add(primaryType.lowercase(Locale.US))
            for (t in types) {
                if (t.isNotBlank()) add(t.lowercase(Locale.US))
            }
        }
        for (t in candidates) {
            EXACT_TYPE_TO_ICON[t]?.let { return it }
        }
        for (t in candidates) {
            when {
                t.contains("pizza") -> return 40
                t.contains("burger") || t.contains("fast_food") -> return 41
                t.contains("bakery") || t.contains("pastry") -> return 42
                t.contains("ice_cream") || t.contains("dessert") -> return 3
                t.contains("breakfast") || t.contains("brunch") || t.contains("diner") -> return 8
                t.contains("coffee") || t.contains("cafe") || t.contains("tea") -> return 6
                t.contains("bar") || t.contains("pub") || t.contains("winery") || t.contains("brewery") -> return 4
                t.contains("takeaway") -> return 5
                t.contains("delivery") -> return 7
                t.contains("restaurant") || t.contains("food") -> return 2
                t.contains("hotel") || t.contains("lodging") || t.contains("motel") || t.contains("hostel") -> return 27
                t.contains("gas") || t.contains("fuel") -> return 30
                t.contains("charging") -> return 28
                t.contains("car_wash") -> return 37
                t.contains("car_repair") || t.contains("mechanic") -> return 35
                t.contains("car_dealer") -> return 22
                t.contains("car_rental") -> return 33
                t.contains("parking") -> return 36
                t.contains("hospital") || t.contains("clinic") || t.contains("doctor") || t.contains("dentist") -> return 32
                t.contains("pharmacy") || t.contains("drugstore") -> return 38
                t.contains("bank") -> return 43
                t.contains("atm") -> return 29
                t.contains("post_office") -> return 46
                t.contains("police") -> return 44
                t.contains("fire_station") -> return 45
                t.contains("school") || t.contains("university") || t.contains("college") -> return 47
                t.contains("airport") -> return 48
                t.contains("train") || t.contains("subway") || t.contains("rail") -> return 49
                t.contains("bus") || t.contains("transit") -> return 50
                t.contains("ferry") || t.contains("marina") || t.contains("harbor") -> return 51
                t.contains("bridge") -> return 52
                t.contains("camp") -> return 53
                t.contains("hik") || t.contains("trail") -> return 54
                t.contains("beach") -> return 55
                t.contains("park") || t.contains("forest") || t.contains("garden") -> return 9
                t.contains("museum") -> return 14
                t.contains("gallery") -> return 13
                t.contains("movie") || t.contains("cinema") -> return 12
                t.contains("amusement") || t.contains("theme_park") -> return 15
                t.contains("library") || t.contains("book") -> return 16
                t.contains("gym") || t.contains("fitness") -> return 11
                t.contains("stadium") -> return 57
                t.contains("bowling") -> return 58
                t.contains("pool") || t.contains("swim") -> return 59
                t.contains("pet") || t.contains("vet") -> return 56
                t.contains("dog") -> return 60
                t.contains("church") || t.contains("worship") || t.contains("mosque") || t.contains("temple") || t.contains("synagogue") -> return 62
                t.contains("landmark") || t.contains("monument") || t.contains("castle") || t.contains("historic") -> return 63
                t.contains("supermarket") || t.contains("grocery") -> return 18
                t.contains("clothing") || t.contains("apparel") || t.contains("shoe") -> return 26
                t.contains("hair") || t.contains("barber") -> return 31
                t.contains("beauty") || t.contains("spa") -> return 20
                t.contains("laundry") -> return 39
                t.contains("convenience") -> return 25
                t.contains("store") || t.contains("shop") || t.contains("mall") -> return 19
            }
        }
        return ICON_DEFAULT_LANDMARK // Quest marker (0) is reserved exclusively for active Google Maps Destination
    }

    private val EXACT_TYPE_TO_ICON: Map<String, Int> = mapOf(
        // Row 0 (Icon 0 = Quest Marker, Icon 1 = Reserved strictly for Bluetooth Parking Car)
        "restaurant" to 2,
        "american_restaurant" to 2,
        "italian_restaurant" to 2,
        "mexican_restaurant" to 2,
        "seafood_restaurant" to 2,
        "steak_house" to 2,
        "sushi_restaurant" to 2,
        "thai_restaurant" to 2,
        "ice_cream_shop" to 3,
        "dessert_shop" to 3,
        "bar" to 4,
        "pub" to 4,
        "wine_bar" to 4,
        "cocktail_bar" to 4,
        "meal_takeaway" to 5,
        "cafe" to 6,
        "coffee_shop" to 6,
        "tea_house" to 6,
        "meal_delivery" to 7,
        // Row 1
        "breakfast_restaurant" to 8,
        "brunch_restaurant" to 8,
        "park" to 9,
        "national_park" to 9,
        "state_park" to 9,
        "performing_arts_theater" to 10,
        "concert_hall" to 10,
        "gym" to 11,
        "fitness_center" to 11,
        "movie_theater" to 12,
        "art_gallery" to 13,
        "art_studio" to 13,
        "museum" to 14,
        "city_hall" to 14,
        "amusement_park" to 15,
        "amusement_center" to 15,
        // Row 2
        "library" to 16,
        "book_store" to 16,
        "night_club" to 17,
        "supermarket" to 18,
        "grocery_store" to 18,
        "department_store" to 18,
        "shopping_mall" to 19,
        "store" to 19,
        "gift_shop" to 19,
        "beauty_salon" to 20,
        "cosmetics_store" to 20,
        "electronics_store" to 21,
        "car_dealer" to 22,
        "sporting_goods_store" to 23,
        // Row 3
        "home_goods_store" to 24,
        "home_improvement_store" to 24,
        "hardware_store" to 24,
        "furniture_store" to 24,
        "convenience_store" to 25,
        "market" to 25,
        "clothing_store" to 26,
        "shoe_store" to 26,
        "hotel" to 27,
        "lodging" to 27,
        "motel" to 27,
        "resort_hotel" to 27,
        "bed_and_breakfast" to 27,
        "electric_vehicle_charging_station" to 28,
        "atm" to 29,
        "gas_station" to 30,
        "hair_care" to 31,
        "hair_salon" to 31,
        "barber_shop" to 31,
        // Row 4
        "hospital" to 32,
        "medical_clinic" to 32,
        "doctor" to 32,
        "dentist" to 32,
        "car_rental" to 33,
        "locksmith" to 33,
        "car_repair" to 35,
        "auto_parts_store" to 35,
        "parking" to 36,
        "car_wash" to 37,
        "pharmacy" to 38,
        "drugstore" to 38,
        "laundry" to 39,
        "dry_cleaning" to 39,
        // Row 5
        "pizza_restaurant" to 40,
        "fast_food_restaurant" to 41,
        "hamburger_restaurant" to 41,
        "bakery" to 42,
        "bank" to 43,
        "police" to 44,
        "fire_station" to 45,
        "post_office" to 46,
        "school" to 47,
        "university" to 47,
        "primary_school" to 47,
        "secondary_school" to 47,
        // Row 6
        "airport" to 48,
        "train_station" to 49,
        "subway_station" to 49,
        "light_rail_station" to 49,
        "bus_station" to 50,
        "bus_stop" to 50,
        "transit_station" to 50,
        "ferry_terminal" to 51,
        "marina" to 51,
        "bridge" to 52,
        "campground" to 53,
        "rv_park" to 53,
        "hiking_area" to 54,
        "beach" to 55,
        // Row 7
        "pet_store" to 56,
        "veterinary_care" to 56,
        "stadium" to 57,
        "arena" to 57,
        "bowling_alley" to 58,
        "swimming_pool" to 59,
        "water_park" to 59,
        "dog_park" to 60,
        "courthouse" to 61,
        "local_government_office" to 61,
        "church" to 62,
        "place_of_worship" to 62,
        "mosque" to 62,
        "temple" to 62,
        "synagogue" to 62,
        "historical_landmark" to 63,
        "monument" to 63,
        "tourist_attraction" to 63,
        "cemetery" to 63,
        "grave_yard" to 63,
        "funeral_home" to 63,
    )
}
