package com.keepebble.core.keep

import com.keepebble.core.protocol.PebbleProtocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class KeepColor(val wireValue: String, val protocolId: Int) {
    DEFAULT("DEFAULT", 0),
    RED("RED", 1),
    ORANGE("ORANGE", 2),
    YELLOW("YELLOW", 3),
    GREEN("GREEN", 4),
    TEAL("TEAL", 5),
    BLUE("BLUE", 6),
    CERULEAN("CERULEAN", 7),
    PURPLE("PURPLE", 8),
    PINK("PINK", 9),
    BROWN("BROWN", 10),
    GRAY("GRAY", 11);

    companion object {
        fun fromWire(value: String?): KeepColor {
            val normalized = value?.trim()?.uppercase() ?: return DEFAULT
            entries.firstOrNull { it.wireValue == normalized }?.let { return it }
            return when (normalized) {
                "WHITE" -> DEFAULT
                "CORAL" -> RED
                "PEACH" -> ORANGE
                "SAND" -> YELLOW
                "MINT" -> GREEN
                "SAGE" -> TEAL
                "FOG" -> BLUE
                "DARK_BLUE", "DARKBLUE", "STORM" -> CERULEAN
                "DUSK" -> PURPLE
                "BLOSSOM" -> PINK
                "CLAY" -> BROWN
                "GREY", "CHALK" -> GRAY
                else -> DEFAULT
            }
        }

        fun fromNode(node: JsonObject): KeepColor {
            val direct = fromWire(node["color"]?.jsonPrimitive?.contentOrNull)
            if (direct != DEFAULT) return direct

            val settingsColor = runCatching {
                node["nodeSettings"]?.jsonObject?.get("color")?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            fromWire(settingsColor).takeIf { it != DEFAULT }?.let { return it }

            val bgObj = runCatching { node["background"]?.jsonObject }.getOrNull()
            val bgColor = runCatching {
                bgObj?.get("color")?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            fromWire(bgColor).takeIf { it != DEFAULT }?.let { return it }

            val bgName = runCatching {
                bgObj?.get("name")?.jsonPrimitive?.contentOrNull
            }.getOrNull()?.trim()?.uppercase()
            return when (bgName) {
                "GROCERY" -> GREEN
                "FOOD" -> ORANGE
                "MUSIC" -> PURPLE
                "RECIPE" -> YELLOW
                "NOTES" -> BLUE
                "PLACES" -> TEAL
                "TRAVEL" -> CERULEAN
                "VIDEO" -> RED
                "CELEBRATION" -> PINK
                else -> DEFAULT
            }
        }
    }
}

enum class NewItemPlacement {
    TOP,
    BOTTOM,
}

@Serializable
data class KeepListItem(
    val id: String,
    val serverId: String? = null,
    val parentId: String,
    val text: String,
    val checked: Boolean,
    val sortValue: Long,
    val superListItemId: String? = null,
    val deleted: Boolean = false,
) {
    val idHash: UInt
        get() = PebbleProtocol.fnv1a32(id)
}

@Serializable
data class KeepChecklist(
    val id: String,
    val serverId: String? = null,
    val title: String,
    val color: KeepColor = KeepColor.DEFAULT,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val trashed: Boolean = false,
    val deleted: Boolean = false,
    val sortValue: Long = 0L,
    val items: List<KeepListItem> = emptyList(),
) {
    val idHash: UInt
        get() = PebbleProtocol.fnv1a32(id)

    val displayTitle: String
        get() = title.ifBlank { "Untitled List" }

    val uncheckedItems: List<KeepListItem>
        get() = items.filter { !it.checked && !it.deleted }

    val checkedItems: List<KeepListItem>
        get() = items.filter { it.checked && !it.deleted }

    /**
     * Items ordered for the Pebble display: unchecked first, then checked (if included).
     */
    fun orderedForWatch(includeChecked: Boolean = true): List<KeepListItem> =
        if (includeChecked) uncheckedItems + checkedItems else uncheckedItems
}

@Serializable
data class KeepStateSnapshot(
    val toVersion: String? = null,
    val rawNodes: Map<String, JsonObject> = emptyMap(),
)

object KeepTimestamp {
    private val FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC)

    fun formatUtc(instant: Instant = Instant.now()): String = FORMATTER.format(instant)

    fun parseEpochMillis(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return try {
            Instant.parse(raw).toEpochMilli()
        } catch (_: Exception) {
            0L
        }
    }

    fun isAfterEpoch(raw: String?): Boolean = parseEpochMillis(raw) > 0L
}
