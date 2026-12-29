package com.keepebble.companion.obelisk

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.keepebble.companion.data.RxDevSettingsPusher
import com.keepebble.core.obelisk.ObeliskQuestSuggestion
import java.util.concurrent.TimeUnit

/**
 * Durable delayed safety-net worker that forwards an Obelisk-detected quest prompt
 * to Clairvoyance ~30 seconds after the prompt completes, even if Android kills the
 * app process before the in-process coroutine finishes.
 */
class ObeliskQuestForwardWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val key = inputData.getString(KEY_QUEST_KEY).orEmpty()
        val title = inputData.getString(KEY_TITLE).orEmpty()
        if (key.isEmpty() || title.isEmpty()) return Result.success()

        val prefs = ObeliskPreferences(applicationContext)
        if (!prefs.load().clairvoyanceQuestPromptsEnabled) return Result.success()
        if (!prefs.markQuestDispatchedIfNew(key)) return Result.success()

        val queries = inputData.getStringArray(KEY_QUERIES)?.toList().orEmpty()
        val dueMs = inputData.getLong(KEY_DUE_EPOCH_MS, 0L).takeIf { it > 0L }
        RxDevSettingsPusher.suggestQuestToClairvoyance(
            context = applicationContext,
            title = title,
            reason = inputData.getString(KEY_REASON).orEmpty(),
            dueLabel = inputData.getString(KEY_DUE_LABEL).orEmpty(),
            dueEpochMs = dueMs,
            importance = inputData.getInt(KEY_IMPORTANCE, 2),
            kind = inputData.getString(KEY_KIND).orEmpty().ifBlank { "HOME" },
            locationLabel = inputData.getString(KEY_LOCATION_LABEL).orEmpty(),
            locationCategory = inputData.getString(KEY_LOCATION_CATEGORY).orEmpty(),
            needsLocationPrompt = inputData.getBoolean(KEY_NEEDS_LOC_PROMPT, false),
            locationPromptQuestion = inputData.getString(KEY_LOC_PROMPT_QUESTION).orEmpty(),
            queries = queries,
        )
        return Result.success()
    }

    companion object {
        private const val KEY_QUEST_KEY = "quest_key"
        private const val KEY_TITLE = "title"
        private const val KEY_REASON = "reason"
        private const val KEY_DUE_LABEL = "due_label"
        private const val KEY_DUE_EPOCH_MS = "due_epoch_ms"
        private const val KEY_IMPORTANCE = "importance"
        private const val KEY_KIND = "kind"
        private const val KEY_LOCATION_LABEL = "location_label"
        private const val KEY_LOCATION_CATEGORY = "location_category"
        private const val KEY_NEEDS_LOC_PROMPT = "needs_loc_prompt"
        private const val KEY_LOC_PROMPT_QUESTION = "loc_prompt_question"
        private const val KEY_QUERIES = "queries"

        fun enqueue(
            context: Context,
            questKey: String,
            quest: ObeliskQuestSuggestion,
            delaySeconds: Long,
        ) {
            val data = Data.Builder()
                .putString(KEY_QUEST_KEY, questKey)
                .putString(KEY_TITLE, quest.title)
                .putString(KEY_REASON, quest.reason)
                .putString(KEY_DUE_LABEL, quest.dueLabel)
                .putLong(KEY_DUE_EPOCH_MS, quest.dueEpochMs ?: 0L)
                .putInt(KEY_IMPORTANCE, quest.importance)
                .putString(KEY_KIND, quest.kind)
                .putString(KEY_LOCATION_LABEL, quest.locationLabel)
                .putString(KEY_LOCATION_CATEGORY, quest.locationCategory)
                .putBoolean(KEY_NEEDS_LOC_PROMPT, quest.needsLocationPrompt)
                .putString(KEY_LOC_PROMPT_QUESTION, quest.locationPromptQuestion)
                .putStringArray(KEY_QUERIES, quest.queries.toTypedArray())
                .build()

            val req = OneTimeWorkRequestBuilder<ObeliskQuestForwardWorker>()
                .setInitialDelay(delaySeconds.coerceAtLeast(5L), TimeUnit.SECONDS)
                .setInputData(data)
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork("obelisk_quest_$questKey", ExistingWorkPolicy.KEEP, req)
        }
    }
}
