package com.keepebble.core.questlog

import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Shared AppMessage protocol and models for Quest Log (Skyrim-inspired Pebble Time 2
 * chronological task & calendar timeline synced with RxDev Pebble Core).
 */
object QuestLogProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("b27d5143-ae60-4c9d-af81-4a1d6c0e5004")

    // AppMessage keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_QUEST_BATCH: UInt = 2u
    const val KEY_BATCH_APPEND: UInt = 3u
    const val KEY_QUEST_INDEX: UInt = 4u
    const val KEY_STATUS: UInt = 5u
    const val KEY_TEXT: UInt = 6u
    const val KEY_QUEST_TITLE: UInt = 7u
    const val KEY_QUEST_DUE: UInt = 8u
    const val KEY_QUEST_LOC: UInt = 9u
    const val KEY_QUEST_FLAGS: UInt = 10u
    const val KEY_QUEST_SOURCE: UInt = 11u

    // Watch -> Phone opcodes
    const val MSG_W2P_START: UByte = 1u
    const val MSG_W2P_REFRESH: UByte = 2u
    const val MSG_W2P_STOP: UByte = 3u
    const val MSG_W2P_REQUEST_DETAIL: UByte = 4u
    const val MSG_W2P_SET_ACTIVE_QUEST: UByte = 5u
    const val MSG_W2P_ASSIGN_LOCATION: UByte = 6u
    const val MSG_W2P_COMPLETE_QUEST: UByte = 7u
    const val MSG_W2P_AI_FIND_LOCATION: UByte = 8u
    const val MSG_W2P_SUGGEST_QUESTS: UByte = 9u
    const val MSG_W2P_ACCEPT_SUGGESTION: UByte = 10u
    const val MSG_W2P_DISMISS_SUGGESTION: UByte = 11u

    // Phone -> Watch opcodes
    const val MSG_P2W_QUEST_BATCH: UByte = 10u
    const val MSG_P2W_QUEST_DETAIL: UByte = 11u
    const val MSG_P2W_STATUS: UByte = 12u
    const val MSG_P2W_ACTIVATED: UByte = 13u
    const val MSG_P2W_SUGGESTION: UByte = 14u

    // Status codes
    const val STATUS_READY: UByte = 0u
    const val STATUS_SYNCING: UByte = 1u
    const val STATUS_ERROR: UByte = 2u

    // Quest flags bitmask
    const val FLAG_ACTIVE: Int = 0x01
    const val FLAG_HAS_LOCATION: Int = 0x02
    const val FLAG_IS_HOME: Int = 0x04
    const val FLAG_IS_OVERDUE: Int = 0x08

    const val MAX_QUESTS: Int = 32
    const val MAX_BATCH_BYTES: Int = 960
    const val MAX_TITLE_BYTES: Int = 44
    const val MAX_DUE_BYTES: Int = 20
    const val MAX_LOC_BYTES: Int = 28

    enum class QuestSource(val code: Int, val label: String) {
        MANUAL(0, "Quest"),
        CALENDAR(1, "Calendar"),
        GOOGLE_TASKS(2, "Tasks"),
        TODOIST(3, "Todoist"),
        TICKTICK(4, "TickTick"),
        ;

        companion object {
            fun fromCode(code: Int): QuestSource =
                entries.firstOrNull { it.code == code } ?: MANUAL
        }
    }

    data class QuestLocation(
        val label: String,
        val lat: Double,
        val lon: Double,
        val isHome: Boolean = false,
    )

    data class QuestItem(
        val id: String,
        val title: String,
        val description: String = "",
        val source: QuestSource = QuestSource.MANUAL,
        val dueEpochMs: Long? = null,
        val dueLabel: String = "Anytime",
        val isOverdue: Boolean = false,
        val isActive: Boolean = false,
        val location: QuestLocation? = null,
        val rawLocationHint: String? = null,
        val externalProjectId: String? = null,
        val externalListId: String? = null,
    )

    fun sortChronological(quests: List<QuestItem>): List<QuestItem> {
        return quests.sortedWith(
            compareBy<QuestItem> { !it.isOverdue }
                .thenBy { it.dueEpochMs == null }
                .thenBy { it.dueEpochMs ?: Long.MAX_VALUE }
                .thenByDescending { it.isActive }
                .thenBy { it.title.lowercase() },
        )
    }

    /**
     * Packs up to [MAX_QUESTS] into binary chunks <= [maxBytesPerChunk].
     * Record layout:
     * `[flags:u8][sourceCode:u8][titleLen:u8][dueLen:u8][locLen:u8][titleUtf8][dueUtf8][locUtf8]`
     */
    fun packQuestBatches(
        quests: List<QuestItem>,
        maxBytesPerChunk: Int = MAX_BATCH_BYTES,
    ): List<ByteArray> {
        val capped = quests.take(MAX_QUESTS)
        if (capped.isEmpty()) {
            return listOf(byteArrayOf(0))
        }
        val chunks = ArrayList<ByteArray>()
        val records = ArrayList<ByteArray>(capped.size)
        var used = 1

        fun flush() {
            if (records.isEmpty()) return
            val out = ByteArrayOutputStream(used)
            out.write(records.size and 0xFF)
            for (r in records) out.write(r)
            chunks.add(out.toByteArray())
            records.clear()
            used = 1
        }

        for (q in capped) {
            val rec = encodeQuestRecord(q)
            if (used + rec.size > maxBytesPerChunk && records.isNotEmpty()) {
                flush()
            }
            if (1 + rec.size <= maxBytesPerChunk) {
                records.add(rec)
                used += rec.size
            }
        }
        flush()
        return if (chunks.isEmpty()) listOf(byteArrayOf(0)) else chunks
    }

    private fun encodeQuestRecord(q: QuestItem): ByteArray {
        val titleBytes = truncateUtf8(q.title.trim().ifEmpty { "Untitled Quest" }, MAX_TITLE_BYTES)
            .toByteArray(Charsets.UTF_8)
        val dueBytes = truncateUtf8(q.dueLabel.trim().ifEmpty { "Anytime" }, MAX_DUE_BYTES)
            .toByteArray(Charsets.UTF_8)
        val locName = q.location?.label ?: q.rawLocationHint.orEmpty()
        val locBytes = truncateUtf8(locName.trim(), MAX_LOC_BYTES)
            .toByteArray(Charsets.UTF_8)

        val flags = (if (q.isActive) FLAG_ACTIVE else 0) or
            (if (q.location != null) FLAG_HAS_LOCATION else 0) or
            (if (q.location?.isHome == true) FLAG_IS_HOME else 0) or
            (if (q.isOverdue) FLAG_IS_OVERDUE else 0)

        val rec = ByteArray(5 + titleBytes.size + dueBytes.size + locBytes.size)
        rec[0] = (flags and 0xFF).toByte()
        rec[1] = (q.source.code and 0xFF).toByte()
        rec[2] = (titleBytes.size and 0xFF).toByte()
        rec[3] = (dueBytes.size and 0xFF).toByte()
        rec[4] = (locBytes.size and 0xFF).toByte()
        var pos = 5
        System.arraycopy(titleBytes, 0, rec, pos, titleBytes.size)
        pos += titleBytes.size
        System.arraycopy(dueBytes, 0, rec, pos, dueBytes.size)
        pos += dueBytes.size
        System.arraycopy(locBytes, 0, rec, pos, locBytes.size)
        return rec
    }

    fun unpackQuestBatch(bytes: ByteArray): List<QuestItem> {
        if (bytes.isEmpty()) return emptyList()
        val count = bytes[0].toInt() and 0xFF
        val out = ArrayList<QuestItem>(count)
        var pos = 1
        for (i in 0 until count) {
            if (pos + 5 > bytes.size) break
            val flags = bytes[pos].toInt() and 0xFF
            val srcCode = bytes[pos + 1].toInt() and 0xFF
            val titleLen = bytes[pos + 2].toInt() and 0xFF
            val dueLen = bytes[pos + 3].toInt() and 0xFF
            val locLen = bytes[pos + 4].toInt() and 0xFF
            pos += 5
            if (pos + titleLen + dueLen + locLen > bytes.size) break
            val title = String(bytes, pos, titleLen, Charsets.UTF_8)
            pos += titleLen
            val due = String(bytes, pos, dueLen, Charsets.UTF_8)
            pos += dueLen
            val locStr = String(bytes, pos, locLen, Charsets.UTF_8)
            pos += locLen

            val hasLoc = (flags and FLAG_HAS_LOCATION) != 0
            val isHome = (flags and FLAG_IS_HOME) != 0
            out.add(
                QuestItem(
                    id = "unpacked_$i",
                    title = title,
                    source = QuestSource.fromCode(srcCode),
                    dueLabel = due,
                    isOverdue = (flags and FLAG_IS_OVERDUE) != 0,
                    isActive = (flags and FLAG_ACTIVE) != 0,
                    location = if (hasLoc && locStr.isNotEmpty()) {
                        QuestLocation(label = locStr, lat = 0.0, lon = 0.0, isHome = isHome)
                    } else {
                        null
                    },
                    rawLocationHint = locStr.takeIf { it.isNotEmpty() },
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
}
