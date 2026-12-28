package com.keepebble.companion.obelisk

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ObeliskSettings(
    val enabled: Boolean = true,
    val clairvoyanceQuestPromptsEnabled: Boolean = true,
    val autoOpenOnPhone: Boolean = true,
    val fastPathEnabled: Boolean = true,
    val useSmsContext: Boolean = true,
    val useGmailContext: Boolean = true,
    val useKeepContext: Boolean = true,
    val useCalendarContext: Boolean = true,
    val questDelaySeconds: Int = 30,
)

@Serializable
data class ObeliskHistoryEntry(
    val turnId: Long,
    val threadId: Long,
    val timestampMs: Long,
    val prompt: String,
    val watchReply: String,
    val phoneDetail: String = "",
    val openUrl: String? = null,
    val actionBadge: String = "",
    val questTitle: String? = null,
    val latencyMs: Long = 0L,
    val usedFastPath: Boolean = false,
)

class ObeliskPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    fun load(): ObeliskSettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return ObeliskSettings()
        return runCatching { json.decodeFromString<ObeliskSettings>(raw) }
            .getOrDefault(ObeliskSettings())
    }

    fun update(transform: (ObeliskSettings) -> ObeliskSettings): ObeliskSettings = synchronized(lock) {
        val next = transform(load()).let {
            it.copy(questDelaySeconds = it.questDelaySeconds.coerceIn(5, 300))
        }
        prefs.edit().putString(KEY_SETTINGS, json.encodeToString(next)).apply()
        next
    }

    fun loadHistory(): List<ObeliskHistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<ObeliskHistoryEntry>>(raw) }
            .getOrDefault(emptyList())
    }

    fun appendHistory(entry: ObeliskHistoryEntry): List<ObeliskHistoryEntry> = synchronized(lock) {
        val current = loadHistory().filterNot { it.turnId == entry.turnId }
        val updated = (listOf(entry) + current).take(MAX_HISTORY_ENTRIES)
        prefs.edit().putString(KEY_HISTORY, json.encodeToString(updated)).apply()
        updated
    }

    fun clearHistory() = synchronized(lock) {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun nextTurnId(): Long = synchronized(lock) {
        val next = prefs.getLong(KEY_NEXT_TURN_ID, 0L) + 1L
        prefs.edit().putLong(KEY_NEXT_TURN_ID, next).apply()
        next
    }

    fun nextThreadId(): Long = synchronized(lock) {
        val next = prefs.getLong(KEY_NEXT_THREAD_ID, 0L) + 1L
        prefs.edit().putLong(KEY_NEXT_THREAD_ID, next).apply()
        next
    }

    /**
     * Atomically marks a delayed Clairvoyance quest key as dispatched so the in-process
     * 30-second coroutine and the WorkManager safety-net worker never emit duplicates.
     */
    fun markQuestDispatchedIfNew(questKey: String): Boolean = synchronized(lock) {
        val clean = questKey.trim()
        if (clean.isEmpty()) return false
        val existing = prefs.getStringSet(KEY_DISPATCHED_QUESTS, emptySet()).orEmpty().toMutableList()
        if (clean in existing) return false
        existing.add(0, clean)
        val trimmed = existing.take(MAX_DISPATCHED_KEYS).toSet()
        prefs.edit().putStringSet(KEY_DISPATCHED_QUESTS, trimmed).apply()
        true
    }

    companion object {
        private const val PREFS_NAME = "rxdev_obelisk_prefs"
        private const val KEY_SETTINGS = "settings_json"
        private const val KEY_HISTORY = "history_json"
        private const val KEY_NEXT_TURN_ID = "next_turn_id"
        private const val KEY_NEXT_THREAD_ID = "next_thread_id"
        private const val KEY_DISPATCHED_QUESTS = "dispatched_quest_keys"
        private const val MAX_HISTORY_ENTRIES = 30
        private const val MAX_DISPATCHED_KEYS = 80
    }
}
