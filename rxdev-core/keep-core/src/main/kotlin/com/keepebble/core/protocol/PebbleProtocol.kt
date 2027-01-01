package com.keepebble.core.protocol

import com.keepebble.core.keep.KeepChecklist
import com.keepebble.core.keep.KeepListItem
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Shared AppMessage protocol definitions matching docs/protocol.md and keepebble-app/src/c/protocol.h.
 */
object PebbleProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01")

    // AppMessage Keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_LIST_INDEX: UInt = 2u
    const val KEY_LIST_COUNT: UInt = 3u
    const val KEY_ITEM_INDEX: UInt = 4u
    const val KEY_ITEM_COUNT: UInt = 5u
    const val KEY_ITEM_HASH: UInt = 6u
    const val KEY_CHECKED: UInt = 7u
    const val KEY_COLOR_ID: UInt = 8u
    const val KEY_UNCHECKED_COUNT: UInt = 9u
    const val KEY_TEXT: UInt = 10u
    const val KEY_STATUS: UInt = 11u
    const val KEY_SEQ: UInt = 12u
    const val KEY_LIST_HASH: UInt = 13u
    const val KEY_SYNC_INTERVAL: UInt = 14u
    const val KEY_KITTY_ODDS: UInt = 15u
    const val KEY_CACHE_DIGEST: UInt = 16u
    const val KEY_BATCH_DATA: UInt = 17u
    const val KEY_META_DIGEST: UInt = 18u
    const val KEY_SCROLL_SPEED: UInt = 19u
    const val DEFAULT_SYNC_INTERVAL_SEC: Int = 15
    const val DEFAULT_KITTY_CHANCE_BPS: Int = 200
    const val DEFAULT_SCROLL_SPEED_PCT: Int = 100
    const val MIN_SCROLL_SPEED_PCT: Int = 50
    const val MAX_SCROLL_SPEED_PCT: Int = 200

    // Watch -> Phone opcodes
    const val MSG_W2P_INIT: UByte = 1u
    const val MSG_W2P_SELECT_LIST: UByte = 2u
    const val MSG_W2P_TOGGLE_ITEM: UByte = 3u
    const val MSG_W2P_ADD_ITEM: UByte = 4u
    const val MSG_W2P_REFRESH: UByte = 5u
    const val MSG_W2P_SILENT_REFRESH: UByte = 6u

    // Phone -> Watch opcodes
    const val MSG_P2W_LIST_META: UByte = 10u
    const val MSG_P2W_LIST_BEGIN: UByte = 11u
    const val MSG_P2W_ITEM_DATA: UByte = 12u
    const val MSG_P2W_SYNC_STATUS: UByte = 13u
    const val MSG_P2W_ITEM_BATCH: UByte = 14u
    const val MSG_P2W_LIST_META_BATCH: UByte = 15u

    // Sync status codes
    const val STATUS_OK: UByte = 0u
    const val STATUS_SYNCING: UByte = 1u
    const val STATUS_AUTH_REQUIRED: UByte = 2u
    const val STATUS_ERROR: UByte = 3u

    // Watch sizing constraints
    const val MAX_LISTS = 12
    const val MAX_ITEMS = 48
    const val MAX_TITLE_BYTES = 36
    const val MAX_TEXT_BYTES = 80
    const val MAX_BATCH_BYTES = 560

    /**
     * Stable 32-bit FNV-1a hash over UTF-8 bytes of a Keep node ID.
     */
    fun fnv1a32(value: String): UInt {
        var hash = 0x811c9dc5u
        val bytes = value.toByteArray(Charsets.UTF_8)
        for (b in bytes) {
            hash = hash xor (b.toUInt() and 0xffu)
            hash *= 0x01000193u
        }
        return hash
    }

    private fun fnv1aUpdateByte(hash: UInt, b: Int): UInt =
        (hash xor (b.toUInt() and 0xffu)) * 0x01000193u

    private fun fnv1aUpdateU32Le(hash: UInt, value: UInt): UInt {
        var h = fnv1aUpdateByte(hash, (value and 0xffu).toInt())
        h = fnv1aUpdateByte(h, ((value shr 8) and 0xffu).toInt())
        h = fnv1aUpdateByte(h, ((value shr 16) and 0xffu).toInt())
        return fnv1aUpdateByte(h, ((value shr 24) and 0xffu).toInt())
    }

    private fun fnv1aUpdateCString(hash: UInt, text: String): UInt {
        var h = hash
        for (b in text.toByteArray(Charsets.UTF_8)) {
            h = fnv1aUpdateByte(h, b.toInt() and 0xff)
        }
        return fnv1aUpdateByte(h, 0)
    }

    /**
     * Deterministic 32-bit FNV-1a digest matching Pebble C store_compute_active_digest().
     * Returns 0u when active list is null (empty). Non-empty results map 0u -> 1u.
     */
    fun computeActiveListDigest(list: KeepChecklist?, showChecked: Boolean): UInt {
        if (list == null) return 0u
        var h = 0x811c9dc5u
        h = fnv1aUpdateU32Le(h, list.idHash)
        h = fnv1aUpdateByte(h, list.color.protocolId)
        h = fnv1aUpdateCString(h, truncateUtf8(list.displayTitle, MAX_TITLE_BYTES))

        val items = list.orderedForWatch(includeChecked = showChecked).take(MAX_ITEMS)
        h = fnv1aUpdateByte(h, items.size)
        for (item in items) {
            h = fnv1aUpdateU32Le(h, item.idHash)
            h = fnv1aUpdateByte(h, if (item.checked) 1 else 0)
            h = fnv1aUpdateCString(h, truncateUtf8(item.text, MAX_TEXT_BYTES))
        }
        return if (h == 0u) 1u else h
    }

    /**
     * Deterministic 32-bit FNV-1a digest matching Pebble C store_compute_meta_digest().
     * Returns 0u when visibleLists is empty. Non-empty results map 0u -> 1u.
     */
    fun computeMetaDigest(visibleLists: List<KeepChecklist>): UInt {
        val capped = visibleLists.take(MAX_LISTS)
        if (capped.isEmpty()) return 0u
        var h = 0x811c9dc5u
        h = fnv1aUpdateByte(h, capped.size)
        for (list in capped) {
            h = fnv1aUpdateU32Le(h, list.idHash)
            h = fnv1aUpdateByte(h, list.color.protocolId)
            h = fnv1aUpdateByte(h, list.uncheckedItems.size.coerceAtMost(255))
            h = fnv1aUpdateCString(h, truncateUtf8(list.displayTitle, MAX_TITLE_BYTES))
        }
        return if (h == 0u) 1u else h
    }

    /**
     * Packs checklist items into binary AppMessage chunks fitting within [maxBatchBytes].
     * Record layout: [idx:1][checked:1][itemHash:4 LE][textLen:1][utf8Text:textLen]
     */
    fun encodeItemBatches(
        items: List<KeepListItem>,
        maxBatchBytes: Int = MAX_BATCH_BYTES,
    ): List<ByteArray> {
        if (items.isEmpty()) return emptyList()
        val capped = items.take(MAX_ITEMS)
        val batches = mutableListOf<ByteArray>()
        var current = ByteArrayOutputStream(maxBatchBytes)

        capped.forEachIndexed { idx, item ->
            val textBytes = truncateUtf8(item.text, MAX_TEXT_BYTES).toByteArray(Charsets.UTF_8)
            val clampedLen = textBytes.size.coerceAtMost(MAX_TEXT_BYTES)
            val recordSize = 7 + clampedLen

            if (current.size() > 0 && current.size() + recordSize > maxBatchBytes) {
                batches.add(current.toByteArray())
                current = ByteArrayOutputStream(maxBatchBytes)
            }

            current.write(idx and 0xFF)
            current.write(if (item.checked) 1 else 0)
            writeU32Le(current, item.idHash)
            current.write(clampedLen and 0xFF)
            current.write(textBytes, 0, clampedLen)
        }

        if (current.size() > 0) {
            batches.add(current.toByteArray())
        }
        return batches
    }

    /**
     * Packs list metadata into binary AppMessage chunks fitting within [maxBatchBytes].
     * Record layout: [idx:1][listHash:4 LE][colorId:1][uncheckedCount:1][titleLen:1][utf8Title:titleLen]
     */
    fun encodeListMetaBatches(
        lists: List<KeepChecklist>,
        maxBatchBytes: Int = MAX_BATCH_BYTES,
    ): List<ByteArray> {
        val capped = lists.take(MAX_LISTS)
        if (capped.isEmpty()) return emptyList()
        val batches = mutableListOf<ByteArray>()
        var current = ByteArrayOutputStream(maxBatchBytes)

        capped.forEachIndexed { idx, list ->
            val titleBytes = truncateUtf8(list.displayTitle, MAX_TITLE_BYTES).toByteArray(Charsets.UTF_8)
            val clampedLen = titleBytes.size.coerceAtMost(MAX_TITLE_BYTES)
            val recordSize = 8 + clampedLen

            if (current.size() > 0 && current.size() + recordSize > maxBatchBytes) {
                batches.add(current.toByteArray())
                current = ByteArrayOutputStream(maxBatchBytes)
            }

            current.write(idx and 0xFF)
            writeU32Le(current, list.idHash)
            current.write(list.color.protocolId and 0xFF)
            current.write(list.uncheckedItems.size.coerceAtMost(255) and 0xFF)
            current.write(clampedLen and 0xFF)
            current.write(titleBytes, 0, clampedLen)
        }

        if (current.size() > 0) {
            batches.add(current.toByteArray())
        }
        return batches
    }

    private fun writeU32Le(out: ByteArrayOutputStream, value: UInt) {
        out.write((value and 0xFFu).toInt())
        out.write(((value shr 8) and 0xFFu).toInt())
        out.write(((value shr 16) and 0xFFu).toInt())
        out.write(((value shr 24) and 0xFFu).toInt())
    }

    /**
     * Truncates a string to fit within maxBytes of UTF-8 without splitting multi-byte characters.
     */
    fun truncateUtf8(input: String, maxBytes: Int): String {
        val cleaned = input.replace('\n', ' ').replace('\r', ' ').trim()
        val encoded = cleaned.toByteArray(Charsets.UTF_8)
        if (encoded.size <= maxBytes) return cleaned
        if (maxBytes <= 3) return "..."

        val target = maxBytes - 3
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < cleaned.length) {
            val cp = cleaned.codePointAt(i)
            val charStr = String(Character.toChars(cp))
            val byteLen = charStr.toByteArray(Charsets.UTF_8).size
            if (used + byteLen > target) break
            sb.append(charStr)
            used += byteLen
            i += Character.charCount(cp)
        }
        return sb.toString().trimEnd() + "..."
    }
}
