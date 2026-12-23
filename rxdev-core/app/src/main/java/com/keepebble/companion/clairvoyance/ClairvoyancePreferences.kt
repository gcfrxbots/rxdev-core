package com.keepebble.companion.clairvoyance

import android.content.Context
import android.content.SharedPreferences
import com.keepebble.core.clairvoyance.ClairvoyanceProtocol

data class ClairvoyanceSettings(
    val enabled: Boolean = true,
    val headingMode: Int = ClairvoyanceProtocol.HEADING_WATCH.toInt(),
    val keepBacklightOn: Boolean = true,
    val maxPois: Int = 24,
    val priorityOrderIds: List<String> = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER.map { it.id },
    val parkingBtAddress: String? = null,
    val parkingBtName: String? = null,
    val savedParkingLat: Double? = null,
    val savedParkingLon: Double? = null,
    val savedParkingAtMs: Long = 0L,
    val parkingBtConnectedSinceMs: Long = 0L,
) {
    val hasSavedParking: Boolean
        get() = savedParkingLat != null && savedParkingLon != null
    fun resolvedPriorityOrder(): List<ClairvoyanceProtocol.PoiCategory> =
        normalizePriorityIds(priorityOrderIds).mapNotNull { ClairvoyanceProtocol.PoiCategory.fromId(it) }

    companion object {
        fun normalizePriorityIds(rawIds: List<String>): List<String> {
            val validIds = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER.map { it.id }
            val result = ArrayList<String>(validIds.size)
            for (id in rawIds) {
                val cat = ClairvoyanceProtocol.PoiCategory.fromId(id)
                if (cat != null && !result.contains(cat.id)) {
                    result.add(cat.id)
                }
            }
            for (fallback in validIds) {
                if (!result.contains(fallback)) {
                    result.add(fallback)
                }
            }
            return result
        }
    }
}

class ClairvoyancePreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ClairvoyanceSettings {
        val rawOrder = prefs.getString(KEY_PRIORITY_ORDER, null)
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER.map { it.id }
        val hasParking = prefs.getBoolean(KEY_HAS_PARKING, false)
        val savedLat = if (hasParking && prefs.contains(KEY_PARKING_LAT_BITS)) {
            java.lang.Double.longBitsToDouble(prefs.getLong(KEY_PARKING_LAT_BITS, 0L))
        } else {
            null
        }
        val savedLon = if (hasParking && prefs.contains(KEY_PARKING_LON_BITS)) {
            java.lang.Double.longBitsToDouble(prefs.getLong(KEY_PARKING_LON_BITS, 0L))
        } else {
            null
        }
        val rawHeadingMode = prefs.getInt(KEY_HEADING_MODE, ClairvoyanceProtocol.HEADING_WATCH.toInt())
        val normalizedHeadingMode = if (rawHeadingMode == ClairvoyanceProtocol.HEADING_PHONE.toInt()) {
            ClairvoyanceProtocol.HEADING_PHONE.toInt()
        } else {
            ClairvoyanceProtocol.HEADING_WATCH.toInt()
        }
        return ClairvoyanceSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            headingMode = normalizedHeadingMode,
            keepBacklightOn = prefs.getBoolean(KEY_KEEP_BACKLIGHT, true),
            maxPois = prefs.getInt(KEY_MAX_POIS, 24).coerceIn(6, 64),
            priorityOrderIds = ClairvoyanceSettings.normalizePriorityIds(rawOrder),
            parkingBtAddress = prefs.getString(KEY_PARKING_BT_ADDR, null)?.takeIf { it.isNotBlank() },
            parkingBtName = prefs.getString(KEY_PARKING_BT_NAME, null)?.takeIf { it.isNotBlank() },
            savedParkingLat = savedLat,
            savedParkingLon = savedLon,
            savedParkingAtMs = prefs.getLong(KEY_PARKING_SAVED_AT, 0L),
            parkingBtConnectedSinceMs = prefs.getLong(KEY_PARKING_BT_CONNECTED_AT, 0L),
        )
    }

    fun update(transform: (ClairvoyanceSettings) -> ClairvoyanceSettings): ClairvoyanceSettings {
        val rawNext = transform(load())
        val normalizedOrder = ClairvoyanceSettings.normalizePriorityIds(rawNext.priorityOrderIds)
        val normalizedHeadingMode = if (rawNext.headingMode == ClairvoyanceProtocol.HEADING_PHONE.toInt()) {
            ClairvoyanceProtocol.HEADING_PHONE.toInt()
        } else {
            ClairvoyanceProtocol.HEADING_WATCH.toInt()
        }
        val next = rawNext.copy(
            headingMode = normalizedHeadingMode,
            maxPois = rawNext.maxPois.coerceIn(6, 64),
            priorityOrderIds = normalizedOrder,
            parkingBtAddress = rawNext.parkingBtAddress?.trim()?.takeIf { it.isNotEmpty() },
            parkingBtName = rawNext.parkingBtName?.trim()?.takeIf { it.isNotEmpty() },
        )
        val editor = prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putInt(KEY_HEADING_MODE, next.headingMode)
            .putBoolean(KEY_KEEP_BACKLIGHT, next.keepBacklightOn)
            .putInt(KEY_MAX_POIS, next.maxPois)
            .putString(KEY_PRIORITY_ORDER, normalizedOrder.joinToString(","))
            .putString(KEY_PARKING_BT_ADDR, next.parkingBtAddress)
            .putString(KEY_PARKING_BT_NAME, next.parkingBtName)
            .putLong(KEY_PARKING_BT_CONNECTED_AT, next.parkingBtConnectedSinceMs)

        if (next.savedParkingLat != null && next.savedParkingLon != null) {
            editor.putBoolean(KEY_HAS_PARKING, true)
                .putLong(KEY_PARKING_LAT_BITS, java.lang.Double.doubleToRawLongBits(next.savedParkingLat))
                .putLong(KEY_PARKING_LON_BITS, java.lang.Double.doubleToRawLongBits(next.savedParkingLon))
                .putLong(KEY_PARKING_SAVED_AT, next.savedParkingAtMs)
        } else {
            editor.putBoolean(KEY_HAS_PARKING, false)
                .remove(KEY_PARKING_LAT_BITS)
                .remove(KEY_PARKING_LON_BITS)
                .putLong(KEY_PARKING_SAVED_AT, 0L)
        }
        editor.apply()
        return next
    }

    companion object {
        private const val PREFS_NAME = "rxdev_clairvoyance_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_HEADING_MODE = "heading_mode"
        private const val KEY_KEEP_BACKLIGHT = "keep_backlight_on"
        private const val KEY_MAX_POIS = "max_pois"
        private const val KEY_PRIORITY_ORDER = "priority_order"
        private const val KEY_PARKING_BT_ADDR = "parking_bt_addr"
        private const val KEY_PARKING_BT_NAME = "parking_bt_name"
        private const val KEY_HAS_PARKING = "has_saved_parking"
        private const val KEY_PARKING_LAT_BITS = "saved_parking_lat_bits"
        private const val KEY_PARKING_LON_BITS = "saved_parking_lon_bits"
        private const val KEY_PARKING_SAVED_AT = "saved_parking_at_ms"
        private const val KEY_PARKING_BT_CONNECTED_AT = "parking_bt_connected_since_ms"
    }
}
