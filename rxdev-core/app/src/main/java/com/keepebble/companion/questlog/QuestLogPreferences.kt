package com.keepebble.companion.questlog

import android.content.Context
import android.content.SharedPreferences
import com.keepebble.core.questlog.LearnedLocationRule
import com.keepebble.core.questlog.QuestLogProtocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class StoredQuestLocation(
    val label: String,
    val lat: Double,
    val lon: Double,
    val isHome: Boolean = false,
) {
    fun toProtocol(): QuestLogProtocol.QuestLocation = QuestLogProtocol.QuestLocation(
        label = label,
        lat = lat,
        lon = lon,
        isHome = isHome,
    )
}

@Serializable
data class StoredLearnedRule(
    val patternKey: String,
    val label: String,
    val lat: Double,
    val lon: Double,
    val isHome: Boolean = false,
    val updatedAtMs: Long = 0L,
) {
    fun toDomain(): LearnedLocationRule = LearnedLocationRule(
        patternKey = patternKey,
        label = label,
        lat = lat,
        lon = lon,
        isHome = isHome,
        updatedAtMs = updatedAtMs,
    )
}

@Serializable
data class StoredManualQuest(
    val id: String,
    val title: String,
    val description: String = "",
    val dueEpochMs: Long? = null,
    val dueLabel: String = "Anytime",
)

data class QuestLogSettings(
    val enabled: Boolean = true,
    val calendarEnabled: Boolean = true,
    val todoistEnabled: Boolean = true,
    val ticktickEnabled: Boolean = true,
    val googleTasksEnabled: Boolean = true,
    val smsContextEnabled: Boolean = false,
    val contactsContextEnabled: Boolean = false,
    val aiRecommendEnabled: Boolean = true,
    val activeQuestId: String? = null,
    val homeLocation: QuestLogProtocol.QuestLocation? = null,
    val explicitLocations: Map<String, QuestLogProtocol.QuestLocation> = emptyMap(),
    val preferredCategoryPlaces: Map<String, QuestLogProtocol.QuestLocation> = emptyMap(),
    val learnedRules: List<LearnedLocationRule> = emptyList(),
    val manualQuests: List<StoredManualQuest> = emptyList(),
    val dismissedQuestIds: Set<String> = emptySet(),
    val dismissedRecommendationKeys: Set<String> = emptySet(),
)

class QuestLogPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): QuestLogSettings {
        val homeLoc = runCatching {
            val raw = prefs.getString(KEY_HOME_LOC, null)
            if (raw.isNullOrBlank()) null else json.decodeFromString<StoredQuestLocation>(raw).toProtocol()
        }.getOrNull()

        val explicitMap = runCatching {
            val raw = prefs.getString(KEY_EXPLICIT_LOCS, null)
            if (raw.isNullOrBlank()) emptyMap() else {
                json.decodeFromString<Map<String, StoredQuestLocation>>(raw)
                    .mapValues { it.value.toProtocol() }
            }
        }.getOrDefault(emptyMap())

        val preferredCatMap = runCatching {
            val raw = prefs.getString(KEY_PREFERRED_CATEGORY_PLACES, null)
            if (raw.isNullOrBlank()) emptyMap() else {
                json.decodeFromString<Map<String, StoredQuestLocation>>(raw)
                    .mapValues { it.value.toProtocol() }
            }
        }.getOrDefault(emptyMap())

        val rules = runCatching {
            val raw = prefs.getString(KEY_LEARNED_RULES, null)
            if (raw.isNullOrBlank()) emptyList() else {
                json.decodeFromString<List<StoredLearnedRule>>(raw).map { it.toDomain() }
            }
        }.getOrDefault(emptyList())

        val manuals = runCatching {
            val raw = prefs.getString(KEY_MANUAL_QUESTS, null)
            if (raw.isNullOrBlank()) emptyList() else json.decodeFromString<List<StoredManualQuest>>(raw)
        }.getOrDefault(emptyList())

        return QuestLogSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            calendarEnabled = prefs.getBoolean(KEY_CALENDAR_ENABLED, true),
            todoistEnabled = prefs.getBoolean(KEY_TODOIST_ENABLED, true),
            ticktickEnabled = prefs.getBoolean(KEY_TICKTICK_ENABLED, true),
            googleTasksEnabled = prefs.getBoolean(KEY_GTASKS_ENABLED, true),
            smsContextEnabled = prefs.getBoolean(KEY_SMS_ENABLED, false),
            contactsContextEnabled = prefs.getBoolean(KEY_CONTACTS_ENABLED, false),
            aiRecommendEnabled = prefs.getBoolean(KEY_AI_RECOMMEND_ENABLED, true),
            activeQuestId = prefs.getString(KEY_ACTIVE_QUEST_ID, null)?.takeIf { it.isNotBlank() },
            homeLocation = homeLoc,
            explicitLocations = explicitMap,
            preferredCategoryPlaces = preferredCatMap,
            learnedRules = rules,
            manualQuests = manuals,
            dismissedQuestIds = prefs.getStringSet(KEY_DISMISSED_IDS, emptySet()).orEmpty().toSet(),
            dismissedRecommendationKeys = prefs.getStringSet(KEY_DISMISSED_REC_KEYS, emptySet()).orEmpty().toSet(),
        )
    }

    fun update(transform: (QuestLogSettings) -> QuestLogSettings): QuestLogSettings {
        val next = transform(load())
        val editor = prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putBoolean(KEY_CALENDAR_ENABLED, next.calendarEnabled)
            .putBoolean(KEY_TODOIST_ENABLED, next.todoistEnabled)
            .putBoolean(KEY_TICKTICK_ENABLED, next.ticktickEnabled)
            .putBoolean(KEY_GTASKS_ENABLED, next.googleTasksEnabled)
            .putBoolean(KEY_SMS_ENABLED, next.smsContextEnabled)
            .putBoolean(KEY_CONTACTS_ENABLED, next.contactsContextEnabled)
            .putBoolean(KEY_AI_RECOMMEND_ENABLED, next.aiRecommendEnabled)
            .putString(KEY_ACTIVE_QUEST_ID, next.activeQuestId)
            .putStringSet(KEY_DISMISSED_IDS, next.dismissedQuestIds)
            .putStringSet(KEY_DISMISSED_REC_KEYS, next.dismissedRecommendationKeys)

        if (next.homeLocation != null) {
            val sHome = StoredQuestLocation(
                label = next.homeLocation.label,
                lat = next.homeLocation.lat,
                lon = next.homeLocation.lon,
                isHome = true,
            )
            editor.putString(KEY_HOME_LOC, json.encodeToString(sHome))
        } else {
            editor.remove(KEY_HOME_LOC)
        }

        val sExplicit = next.explicitLocations.mapValues { (_, v) ->
            StoredQuestLocation(v.label, v.lat, v.lon, v.isHome)
        }
        editor.putString(KEY_EXPLICIT_LOCS, json.encodeToString(sExplicit))

        val sPreferred = next.preferredCategoryPlaces.mapValues { (_, v) ->
            StoredQuestLocation(v.label, v.lat, v.lon, v.isHome)
        }
        editor.putString(KEY_PREFERRED_CATEGORY_PLACES, json.encodeToString(sPreferred))

        val sRules = next.learnedRules.take(80).map {
            StoredLearnedRule(it.patternKey, it.label, it.lat, it.lon, it.isHome, it.updatedAtMs)
        }
        editor.putString(KEY_LEARNED_RULES, json.encodeToString(sRules))
        editor.putString(KEY_MANUAL_QUESTS, json.encodeToString(next.manualQuests.take(40)))
        editor.apply()
        return next
    }

    companion object {
        private const val PREFS_NAME = "rxdev_questlog_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_CALENDAR_ENABLED = "calendar_enabled"
        private const val KEY_TODOIST_ENABLED = "todoist_enabled"
        private const val KEY_TICKTICK_ENABLED = "ticktick_enabled"
        private const val KEY_GTASKS_ENABLED = "gtasks_enabled"
        private const val KEY_SMS_ENABLED = "sms_context_enabled"
        private const val KEY_CONTACTS_ENABLED = "contacts_context_enabled"
        private const val KEY_AI_RECOMMEND_ENABLED = "ai_recommend_enabled"
        private const val KEY_ACTIVE_QUEST_ID = "active_quest_id"
        private const val KEY_HOME_LOC = "home_loc_json"
        private const val KEY_EXPLICIT_LOCS = "explicit_locs_json"
        private const val KEY_PREFERRED_CATEGORY_PLACES = "preferred_cat_places_json"
        private const val KEY_LEARNED_RULES = "learned_rules_json"
        private const val KEY_MANUAL_QUESTS = "manual_quests_json"
        private const val KEY_DISMISSED_IDS = "dismissed_ids"
        private const val KEY_DISMISSED_REC_KEYS = "dismissed_rec_keys"
    }
}
