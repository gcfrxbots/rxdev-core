package com.keepebble.core.obelisk

import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Shared AppMessage protocol and text sanitization helpers for Obelisk,
 * the fast voice-first Gemini assistant watchapp for Pebble.
 */
object ObeliskProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("d49f7365-cf82-4e1f-ab03-6c3f8e2a7006")

    // AppMessage keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_TURN_ID: UInt = 2u
    const val KEY_THREAD_ID: UInt = 3u
    const val KEY_PROMPT: UInt = 4u
    const val KEY_REPLY: UInt = 5u
    const val KEY_ACTION_BADGE: UInt = 6u
    const val KEY_FLAGS: UInt = 7u
    const val KEY_TIMER_SEC: UInt = 8u
    const val KEY_ALARM_EPOCH: UInt = 9u
    const val KEY_LABEL: UInt = 10u
    const val KEY_LATENCY_MS: UInt = 11u

    // Watch -> Phone opcodes
    const val MSG_W2P_INIT: UByte = 1u
    const val MSG_W2P_PROMPT: UByte = 2u
    const val MSG_W2P_FOLLOWUP: UByte = 3u
    const val MSG_W2P_OPEN_ON_PHONE: UByte = 4u

    // Phone -> Watch opcodes
    const val MSG_P2W_READY: UByte = 10u
    const val MSG_P2W_REPLY: UByte = 11u
    const val MSG_P2W_ERROR: UByte = 12u

    // Reply flags (uint16 bitmask)
    const val FLAG_OPENED_ON_PHONE: Int = 1
    const val FLAG_QUEST_SCHEDULED: Int = 2
    const val FLAG_HAS_TIMER: Int = 4
    const val FLAG_HAS_ALARM: Int = 8
    const val FLAG_IS_ERROR: Int = 16
    const val FLAG_FAST_PATH: Int = 32

    // Byte limits matching watchapp buffers
    const val MAX_PROMPT_BYTES = 192
    const val MAX_REPLY_BYTES = 300
    const val MAX_BADGE_BYTES = 31
    const val MAX_LABEL_BYTES = 23

    private val mdHeadingRegex = Regex("^#{1,6}\\s+", RegexOption.MULTILINE)
    private val mdBulletRegex = Regex("^\\s*[-*•]+\\s+", RegexOption.MULTILINE)
    private val mdLinkRegex = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val mdEmphasisRegex = Regex("(\\*\\*|__|\\*|_|~~|`)")
    private val multiBlankRegex = Regex("\\n{3,}")
    private val horizSpaceRegex = Regex("[ \\t\\r]+")
    private val spaceBeforeNewlineRegex = Regex("[ \\t]+\\n")

    /**
     * Strips markdown, converts non-ASCII smart punctuation to crisp Pebble-safe characters,
     * preserves intentional paragraph breaks, and truncates cleanly on a UTF-8 boundary.
     */
    fun sanitizeForWatch(raw: String, maxBytes: Int = MAX_REPLY_BYTES): String {
        if (raw.isBlank() || maxBytes <= 0) return ""
        var text = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u2014', '-')
            .replace('\u2013', '-')
            .replace("\u2026", "...")
            .replace('\u00A0', ' ')

        text = mdLinkRegex.replace(text, "$1")
        text = mdHeadingRegex.replace(text, "")
        text = mdBulletRegex.replace(text, "- ")
        text = mdEmphasisRegex.replace(text, "")
        text = horizSpaceRegex.replace(text, " ")
        text = spaceBeforeNewlineRegex.replace(text, "\n")
        text = multiBlankRegex.replace(text, "\n\n")
        text = text.trim()

        val cleaned = buildString(text.length) {
            for (ch in text) {
                when {
                    ch == '\n' -> append('\n')
                    ch.code in 0x20..0x7E -> append(ch)
                    ch.code in 0xC0..0xFF -> append(ch)
                    else -> {
                        // Drop emoji / unsupported symbols cleanly so Pebble never renders tofu boxes
                        if (isNotEmpty() && last() != ' ' && last() != '\n') append(' ')
                    }
                }
            }
        }.replace(horizSpaceRegex, " ").trim()

        return truncateUtf8(cleaned, maxBytes, addEllipsis = true)
    }

    fun truncateUtf8(text: String, maxBytes: Int, addEllipsis: Boolean = false): String {
        if (maxBytes <= 0) return ""
        val trimmed = text.trim()
        val rawBytes = trimmed.toByteArray(Charsets.UTF_8)
        if (rawBytes.size <= maxBytes) return trimmed

        val reserve = if (addEllipsis && maxBytes > 6) 3 else 0
        val limit = maxBytes - reserve
        val out = ByteArrayOutputStream(maxBytes)
        var lastSpaceSize = -1
        for (ch in trimmed) {
            val encoded = ch.toString().toByteArray(Charsets.UTF_8)
            if (out.size() + encoded.size > limit) break
            if (ch == ' ' || ch == '\n') lastSpaceSize = out.size()
            out.write(encoded)
        }
        val slice = if (lastSpaceSize >= limit / 2) {
            out.toByteArray().copyOf(lastSpaceSize)
        } else {
            out.toByteArray()
        }
        val base = slice.toString(Charsets.UTF_8).trimEnd('.', ',', ';', ':', '-', ' ', '\n')
        return if (reserve > 0 && base.isNotEmpty()) "$base..." else base
    }
}
