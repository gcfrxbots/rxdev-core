package com.rxdev.clairvoyance

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CvPlace(
    val label: String,
    val lat: Double,
    val lon: Double,
    val isHome: Boolean = false,
)

@Serializable
data class CvQuest(
    val id: String,
    val title: String,
    val notes: String = "",
    val source: String = "manual", // manual, calendar, todoist, ticktick, gtasks, oracle, voice, temp
    val dueEpochMs: Long,
    val dueLabel: String,
    val importance: Int = 2, // 1..5
    val location: CvPlace? = null,
    val locationCategory: String = "",
    val externalProjectId: String? = null,
    val externalListId: String? = null,
    val completed: Boolean = false,
    val deleted: Boolean = false,
    val isTemporary: Boolean = false,
    val entryType: String = "task", // task, event, reminder, all_day, manual, oracle, voice, temp
    val calendarId: Long? = null,
)

@Serializable
data class DismissedOracleEntry(
    val key: String,
    val title: String,
    val reason: String = "",
    val locationLabel: String = "",
    val dismissedAtMs: Long = 0L,
)

@Serializable
data class CvQuestRefinement(
    val id: String,
    val currentTitle: String,
    val currentNotes: String = "",
    val currentDueLabel: String,
    val currentImportance: Int,
    val currentLocationLabel: String,
    val suggestedTitle: String? = null,
    val suggestedNotes: String? = null,
    val suggestedImportance: Int? = null,
    val suggestedDueLabel: String? = null,
    val suggestedDueEpochMs: Long? = null,
    val suggestedLocation: CvPlace? = null,
    val suggestedLocationCategory: String = "",
    val reason: String = "",
)

@Serializable
data class CvOracleSuggestion(
    val key: String,
    val title: String,
    val reason: String,
    val dueLabel: String,
    val dueEpochMs: Long,
    val importance: Int = 2,
    val location: CvPlace? = null,
    val locationCategory: String = "",
    val needsLocationPrompt: Boolean = false,
    val locationPromptQuestion: String = "",
)

enum class QuestSortMode { CHRONOLOGICAL, IMPORTANCE }

@Serializable
data class CvSettings(
    val calendarEnabled: Boolean = false,
    val todoistEnabled: Boolean = false,
    val ticktickEnabled: Boolean = false,
    val googleTasksEnabled: Boolean = false,
    val keepEnabled: Boolean = false,
    val keepGroceryListTitle: String = "Grocery List",
    val keepMinItemsForQuest: Int = 5,
    val importTasksEnabled: Boolean = true,
    val importEventsEnabled: Boolean = true,
    val importRemindersEnabled: Boolean = true,
    val importAllDayEnabled: Boolean = true,
    val excludedCalendarIds: Set<Long> = emptySet(),
    val gmailContextEnabled: Boolean = false,
    val smsContextEnabled: Boolean = false,
    val contactsContextEnabled: Boolean = false,
    val autoObeliskEnabled: Boolean = false,
    val autoObeliskIntervalHours: Int = 6,
    val mapsHistoryHintEnabled: Boolean = true,
    val arrivalNotifyEnabled: Boolean = true,
    val keepBacklightOnWatch: Boolean = true,
    val headingMode: Int = 0, // 0 = Watch Compass, 2 = Phone Compass
    val maxPois: Int = 24,
    val rangeMeters: Int = 1600,
    val poiPriorityOrder: List<String> = com.keepebble.core.clairvoyance.ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER.map { it.id },
    val parkingBtAddress: String? = null,
    val parkingBtName: String? = null,
    val savedParkingLat: Double? = null,
    val savedParkingLon: Double? = null,
    val savedParkingAtMs: Long = 0L,
    val parkingBtConnectedSinceMs: Long = 0L,
    val updateChannel: String = "main",
    val installedWatchVersion: String = "",
    val installedWatchSha256: String = "",
    val googleAccountEmail: String? = null,
    val googleSignedIn: Boolean = false,
    val googleGrantedScopes: Set<String> = emptySet(),
    val sortMode: String = "CHRONOLOGICAL",
    val totalXp: Int = 0,
    val activeQuestId: String? = null,
    val homeLocation: CvPlace? = null,
    val preferredCategoryPlaces: Map<String, CvPlace> = emptyMap(),
    val questOverrides: Map<String, CvQuest> = emptyMap(),
    val obeliskEditedFingerprints: Map<String, String> = emptyMap(),
    val manualQuests: List<CvQuest> = emptyList(),
    val deletedExternalIds: Set<String> = emptySet(),
    val completedExternalIds: Set<String> = emptySet(),
    val dismissedOracleKeys: Set<String> = emptySet(),
    val dismissedOracleHistory: List<DismissedOracleEntry> = emptyList(),
    val completedQuestHistory: List<DismissedOracleEntry> = emptyList(),
    val pendingOracleSuggestions: List<CvOracleSuggestion> = emptyList(),
    val lastNotifiedQuestId: String? = null,
    val mapsNavActive: Boolean = false,
    val mapsNavName: String = "",
    val mapsNavQuery: String = "",
) {
    val hasSavedParking: Boolean
        get() = savedParkingLat != null && savedParkingLon != null
}

class ClairvoyanceStore(context: Context) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val securePrefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse {
        appContext.getSharedPreferences(SECURE_PREFS_NAME + "_fallback", Context.MODE_PRIVATE)
    }

    fun load(): CvSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null) ?: return CvSettings()
        return runCatching { json.decodeFromString<CvSettings>(raw) }.getOrDefault(CvSettings())
    }

    fun update(transform: (CvSettings) -> CvSettings): CvSettings {
        val next = transform(load())
        prefs.edit().putString(KEY_SETTINGS_JSON, json.encodeToString(next)).apply()
        return next
    }

    fun loadCachedQuests(): List<CvQuest> {
        val raw = prefs.getString(KEY_CACHED_QUESTS_JSON, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<CvQuest>>(raw) }.getOrDefault(emptyList())
    }

    fun saveCachedQuests(quests: List<CvQuest>) {
        prefs.edit().putString(KEY_CACHED_QUESTS_JSON, json.encodeToString(quests)).apply()
    }

    fun getToken(key: String): String? = securePrefs.getString(key, null)?.takeIf { it.isNotBlank() }

    fun saveToken(key: String, value: String?) {
        val editor = securePrefs.edit()
        if (value.isNullOrBlank()) editor.remove(key) else editor.putString(key, value.trim())
        editor.apply()
    }

    fun getStoredTokenKeys(): Set<String> = listOf(
        TOKEN_GEMINI,
        TOKEN_TODOIST,
        TOKEN_TICKTICK,
        TOKEN_KEEP_MASTER,
    ).filter { !getToken(it).isNullOrBlank() }.toSet()

    companion object {
        private const val PREFS_NAME = "clairvoyance_store_prefs"
        private const val SECURE_PREFS_NAME = "clairvoyance_secure_tokens"
        private const val KEY_SETTINGS_JSON = "settings_json"
        private const val KEY_CACHED_QUESTS_JSON = "cached_quests_json"

        const val TOKEN_GEMINI = "gemini"
        const val TOKEN_GMAIL = "gmail"
        const val TOKEN_GTASKS = "gtasks"
        const val TOKEN_TODOIST = "todoist"
        const val TOKEN_TICKTICK = "ticktick"
        const val TOKEN_KEEP_EMAIL = "keep_email"
        const val TOKEN_KEEP_MASTER = "keep_master_token"
        const val TOKEN_KEEP_ANDROID_ID = "keep_android_id"
        const val TOKEN_KEEP_ACCESS = "keep_access_token"
        const val TOKEN_KEEP_ACCESS_EXPIRY = "keep_access_expiry"
    }
}
