package com.keepebble.companion.clairvoyance

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import com.keepebble.companion.pebble.PebbleAppWakeHelper
import com.keepebble.core.clairvoyance.MapsNavigationParser
import com.keepebble.core.clairvoyance.ParsedMapsNotification
import com.keepebble.core.watchdog.PebbleNotificationStatus
import com.keepebble.core.watchdog.PebbleWatchdogEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MapsNavigationSignal(
    val active: Boolean = false,
    val destinationHint: String? = null,
    val updatedAtMs: Long = 0L,
)

/**
 * Passively observes ongoing Google Maps turn-by-turn navigation notifications
 * so Clairvoyance can keep the active destination Quest Marker on the watch
 * compass whenever navigation is active on the phone.
 */
class ClairvoyanceNavNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        syncFromActiveNotifications()
        syncPebbleNotificationState()
    }

    override fun onListenerDisconnected() {
        if (activeInstance === this) {
            activeInstance = null
        }
        MapsNavigationTracker.onNotificationUpdate(
            active = false,
            parsed = ParsedMapsNotification(isNavigation = false),
            listenerConnected = false,
        )
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg in PebbleAppWakeHelper.KNOWN_PEBBLE_PACKAGES) {
            syncPebbleNotificationState(changedPackage = pkg)
        }
        if (pkg != MAPS_PACKAGE) return
        val n = sbn.notification ?: return
        val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0 || sbn.isOngoing
        if (!ongoing) return

        val parsed = parseNotification(this, sbn)
        if (parsed.isNavigation) {
            _navState.value = MapsNavigationSignal(
                active = true,
                destinationHint = parsed.destinationHint,
                updatedAtMs = System.currentTimeMillis(),
            )
            MapsNavigationTracker.onNotificationUpdate(
                active = true,
                parsed = parsed,
                listenerConnected = true,
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg in PebbleAppWakeHelper.KNOWN_PEBBLE_PACKAGES) {
            syncPebbleNotificationState(changedPackage = pkg)
        }
        if (pkg != MAPS_PACKAGE) return
        syncFromActiveNotifications()
    }

    private fun syncPebbleNotificationState(changedPackage: String? = null) {
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val pebbleSbns = active.filter { sbn ->
            sbn.packageName in PebbleAppWakeHelper.KNOWN_PEBBLE_PACKAGES &&
                ((sbn.notification?.flags ?: 0) and Notification.FLAG_ONGOING_EVENT != 0 || sbn.isOngoing)
        }
        if (pebbleSbns.isEmpty()) {
            val pkg = changedPackage ?: _pebbleNotificationState.value?.packageName ?: return
            _pebbleNotificationState.value = PebbleNotificationSignal(
                packageName = pkg,
                hasOngoing = false,
                status = PebbleNotificationStatus.REMOVED,
                summary = "Ongoing notification removed",
                updatedAtMs = System.currentTimeMillis(),
            )
            return
        }

        val target = pebbleSbns.firstOrNull { changedPackage != null && it.packageName == changedPackage }
            ?: pebbleSbns.first()
        val texts = target.notification?.let { extractNotificationTexts(this, it) }.orEmpty()
        val status = PebbleWatchdogEngine.classifyNotificationTexts(texts = texts, hasOngoing = true)
        val summary = texts.firstOrNull { it.isNotBlank() }?.take(64)
        _pebbleNotificationState.value = PebbleNotificationSignal(
            packageName = target.packageName,
            hasOngoing = true,
            status = status,
            summary = summary,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    private fun syncFromActiveNotifications() {
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        var bestParsed: ParsedMapsNotification? = null
        for (sbn in active) {
            if (sbn.packageName != MAPS_PACKAGE) continue
            val n = sbn.notification ?: continue
            val ongoing = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0 || sbn.isOngoing
            if (!ongoing) continue
            val parsed = parseNotification(this, sbn)
            if (parsed.isNavigation) {
                bestParsed = parsed
                break
            }
        }

        if (bestParsed != null) {
            _navState.value = MapsNavigationSignal(
                active = true,
                destinationHint = bestParsed.destinationHint,
                updatedAtMs = System.currentTimeMillis(),
            )
            MapsNavigationTracker.onNotificationUpdate(
                active = true,
                parsed = bestParsed,
                listenerConnected = true,
            )
        } else {
            _navState.value = MapsNavigationSignal(
                active = false,
                destinationHint = null,
                updatedAtMs = System.currentTimeMillis(),
            )
            MapsNavigationTracker.onNotificationUpdate(
                active = false,
                parsed = ParsedMapsNotification(isNavigation = false),
                listenerConnected = true,
            )
        }
    }

    data class PebbleNotificationSignal(
        val packageName: String,
        val hasOngoing: Boolean,
        val status: PebbleNotificationStatus,
        val summary: String? = null,
        val updatedAtMs: Long = 0L,
    )

    companion object {
        const val MAPS_PACKAGE = "com.google.android.apps.maps"

        @Volatile
        private var activeInstance: ClairvoyanceNavNotificationService? = null

        private val _navState = MutableStateFlow(MapsNavigationSignal())
        val navState: StateFlow<MapsNavigationSignal> = _navState.asStateFlow()

        private val _pebbleNotificationState = MutableStateFlow<PebbleNotificationSignal?>(null)
        val pebbleNotificationState: StateFlow<PebbleNotificationSignal?> = _pebbleNotificationState.asStateFlow()

        fun isListenerConnected(): Boolean = activeInstance != null

        fun refreshNow() {
            activeInstance?.syncFromActiveNotifications()
        }

        fun exitMapsNavigation(): Boolean {
            val service = activeInstance ?: return false
            val active = runCatching { service.activeNotifications }.getOrNull().orEmpty()
            val navSbn = active.firstOrNull {
                it.packageName == MAPS_PACKAGE && isMapsNavigationNotification(it, service)
            } ?: return false
            val exitAction = navSbn.notification?.actions?.firstOrNull { act ->
                val label = act.title?.toString()?.lowercase().orEmpty()
                label.contains("exit") || label.contains("stop")
            } ?: return false
            return runCatching {
                exitAction.actionIntent?.send()
                true
            }.getOrDefault(false)
        }

        fun isServiceEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ) ?: return false
            val target = ComponentName(context, ClairvoyanceNavNotificationService::class.java).flattenToString()
            return flat.split(':').any { it.equals(target, ignoreCase = true) }
        }

        internal fun isMapsNavigationNotification(
            sbn: StatusBarNotification,
            context: Context? = null,
        ): Boolean {
            val n = sbn.notification ?: return false
            if ((n.flags and Notification.FLAG_ONGOING_EVENT) == 0 && !sbn.isOngoing) return false
            return parseNotification(context, sbn).isNavigation
        }

        internal fun parseNotification(
            context: Context?,
            sbn: StatusBarNotification,
        ): ParsedMapsNotification {
            val n = sbn.notification ?: return ParsedMapsNotification(isNavigation = false)
            val hasExitAction = n.actions?.any { act ->
                val label = act.title?.toString()?.lowercase().orEmpty()
                label.contains("exit") || label.contains("stop navigation") || label.contains("close navigation")
            } == true
            val isNavCategory = n.category == Notification.CATEGORY_NAVIGATION
            val texts = extractNotificationTexts(context, n)
            return MapsNavigationParser.parseNotificationTexts(
                texts = texts,
                hasExitAction = hasExitAction,
                isNavigationCategory = isNavCategory,
            )
        }

        @Suppress("DEPRECATION")
        internal fun extractNotificationTexts(context: Context?, n: Notification): List<String> {
            val out = ArrayList<String>(12)
            val extras = n.extras
            if (extras != null) {
                listOf(
                    Notification.EXTRA_SUB_TEXT,
                    Notification.EXTRA_TITLE,
                    Notification.EXTRA_TITLE_BIG,
                    Notification.EXTRA_TEXT,
                    Notification.EXTRA_BIG_TEXT,
                    Notification.EXTRA_SUMMARY_TEXT,
                    Notification.EXTRA_INFO_TEXT,
                ).forEach { key ->
                    extras.getCharSequence(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        out.add(it)
                    }
                }
                extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { cs ->
                    cs?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
                }
            }

            if (context != null) {
                extractRemoteViewTexts(context, n.bigContentView, out)
                extractRemoteViewTexts(context, n.contentView, out)
            }
            return out.distinct()
        }

        private fun extractRemoteViewTexts(
            context: Context,
            remoteViews: RemoteViews?,
            out: MutableList<String>,
        ) {
            if (remoteViews == null) return
            runCatching {
                val pkgCtx = context.createPackageContext(MAPS_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
                val parent = FrameLayout(pkgCtx)
                val inflated = remoteViews.apply(pkgCtx, parent)
                val queue = ArrayDeque<View>()
                queue.addLast(inflated)
                var visited = 0
                while (queue.isNotEmpty() && visited < 80) {
                    val v = queue.removeFirst()
                    visited++
                    if (v is TextView) {
                        val t = v.text?.toString()?.trim()
                        if (!t.isNullOrEmpty()) {
                            out.add(t)
                        }
                    } else if (v is ViewGroup) {
                        for (i in 0 until v.childCount) {
                            v.getChildAt(i)?.let { queue.addLast(it) }
                        }
                    }
                }
            }
        }
    }
}
