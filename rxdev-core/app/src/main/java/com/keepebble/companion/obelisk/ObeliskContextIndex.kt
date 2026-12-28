package com.keepebble.companion.obelisk

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.util.Log
import androidx.core.content.ContextCompat
import com.keepebble.companion.core.HealthLogModule
import com.keepebble.companion.core.LaunchpadModule
import com.keepebble.companion.core.QuestLogModule
import com.keepebble.companion.data.CredentialStore
import com.keepebble.companion.data.KeepRepository
import com.keepebble.companion.data.RxDevSettingsPusher
import com.keepebble.companion.questlog.CalendarProviderClient
import com.keepebble.companion.questlog.DeviceContextReader
import com.keepebble.companion.questlog.QuestLogPreferences
import com.keepebble.core.healthlog.HealthLogProtocol
import com.keepebble.core.launchpad.LaunchpadProtocol
import com.keepebble.core.obelisk.ObeliskContextSnapshot
import com.keepebble.core.questlog.GeminiLocationClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class ObeliskIntegrationStatus(
    val hasGeminiKey: Boolean = false,
    val hasClairvoyanceLink: Boolean = false,
    val hasSmsPerm: Boolean = false,
    val hasContactsPerm: Boolean = false,
    val hasCalendarReadPerm: Boolean = false,
    val hasCalendarWritePerm: Boolean = false,
    val hasKeepSignedIn: Boolean = false,
    val hasDndPolicyAccess: Boolean = false,
    val cachedSmsCount: Int = 0,
    val cachedGmailCount: Int = 0,
)

data class ResolvedObeliskContext(
    val snapshot: ObeliskContextSnapshot,
    val fallbackGeminiKey: String?,
    val status: ObeliskIntegrationStatus,
)

/**
 * Fast, RAM-cached context aggregator for Obelisk.
 * Prewarms immediately when Obelisk opens on Pebble so personal SMS/Gmail/Calendar/Keep
 * and live local Open-Meteo weather queries execute without cold delays.
 */
class ObeliskContextIndex(
    context: Context,
    private val credentialStore: CredentialStore,
    private val keepRepository: KeepRepository,
    private val launchpadModule: LaunchpadModule,
    private val healthLogModule: HealthLogModule,
    private val questLogPrefs: QuestLogPreferences,
    private val geminiLocationClient: GeminiLocationClient = GeminiLocationClient(),
) {
    private val appContext = context.applicationContext
    private val smsMutex = Mutex()
    private val gmailMutex = Mutex()
    private val weatherMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val weatherHttp = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var smsCache: List<String> = emptyList()
    @Volatile
    private var smsLastScanMs: Long = 0L
    @Volatile
    private var smsLastDateMs: Long = 0L
    @Volatile
    private var contactNamesCache: List<String> = emptyList()
    @Volatile
    private var contactAddressesCache: List<String> = emptyList()
    @Volatile
    private var contactsLastScanMs: Long = 0L
    @Volatile
    private var gmailCache: List<String> = emptyList()
    @Volatile
    private var gmailLastFetchMs: Long = 0L
    @Volatile
    private var weatherCache: String? = null
    @Volatile
    private var weatherLastFetchMs: Long = 0L
    @Volatile
    private var clairvoyanceQuestsCache: List<String> = emptyList()
    @Volatile
    private var clairvoyanceHomeLabel: String? = null
    @Volatile
    private var clairvoyanceHomeLat: Double? = null
    @Volatile
    private var clairvoyanceHomeLon: Double? = null
    @Volatile
    private var clairvoyanceGeminiKey: String? = null
    @Volatile
    private var clairvoyanceLastPollMs: Long = 0L

    suspend fun prewarm(settings: ObeliskSettings) = withContext(Dispatchers.IO) {
        runCatching {
            buildContext(settings, allowNetworkRefresh = false)
            refreshWeatherIfNeeded(System.currentTimeMillis(), allowNetworkRefresh = true)
        }.onFailure { Log.w(TAG, "Context prewarm failed", it) }
    }

    suspend fun buildContext(
        settings: ObeliskSettings,
        allowNetworkRefresh: Boolean = true,
    ): ResolvedObeliskContext = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val nowFmt = SimpleDateFormat("yyyy-MM-dd HH:mm (EEEE)", Locale.US).format(Date(now))

        val cvLinked = isClairvoyanceSignatureMatched()
        if (cvLinked && (now - clairvoyanceLastPollMs > CLAIRVOYANCE_POLL_TTL_MS || allowNetworkRefresh)) {
            queryClairvoyanceContext(allowRefresh = allowNetworkRefresh && settings.useGmailContext)
        }

        if (hasPerm(Manifest.permission.READ_CONTACTS) && now - contactsLastScanMs > CONTACTS_TTL_MS) {
            refreshContactsCache(now)
        }

        val smsList = if (settings.useSmsContext) {
            val localSms = refreshSmsIfNeeded(now)
            localSms.ifEmpty { smsCache }
        } else {
            emptyList()
        }

        val gmailList = if (settings.useGmailContext) {
            refreshCoreGmailIfNeeded(now, allowNetworkRefresh)
        } else {
            emptyList()
        }

        val weatherSummary = refreshWeatherIfNeeded(now, allowNetworkRefresh)
        val healthSummary = buildHealthSummary()

        val calendarEvents = if (settings.useCalendarContext && CalendarProviderClient.hasCalendarPermission(appContext)) {
            CalendarProviderClient.fetchUpcomingEvents(appContext, nowMs = now, daysAhead = 7, maxEvents = 10)
                .map { ev ->
                    val loc = ev.rawLocationHint?.takeIf { it.isNotBlank() }?.let { " @ $it" }.orEmpty()
                    "${ev.title} (${ev.dueLabel}$loc)"
                }
        } else {
            emptyList()
        }

        val keepSummaries = if (settings.useKeepContext && keepRepository.isSignedIn()) {
            keepRepository.getCachedChecklists().take(8).map { list ->
                val unchecked = list.uncheckedItems.take(10).joinToString(", ") { it.text }
                if (unchecked.isNotBlank()) "${list.title}: $unchecked" else "${list.title}: (empty)"
            }
        } else {
            emptyList()
        }

        val homeLabel = questLogPrefs.load().homeLocation?.label
            ?: clairvoyanceHomeLabel
            ?: "Home"

        val appNames = buildKnownPebbleAppNames()

        val coreGemini = credentialStore.getQuestSourceToken(QuestLogModule.TOKEN_GEMINI)
        val fallbackGemini = if (coreGemini.isNullOrBlank()) clairvoyanceGeminiKey else null

        val status = computeStatus(
            cvLinked = cvLinked,
            hasGemini = !coreGemini.isNullOrBlank() || !fallbackGemini.isNullOrBlank(),
        )

        ResolvedObeliskContext(
            snapshot = ObeliskContextSnapshot(
                nowFormatted = nowFmt,
                homeLabel = homeLabel,
                weatherSummary = weatherSummary,
                healthSummary = healthSummary,
                smsSnippets = smsList,
                gmailSnippets = gmailList,
                contactNames = contactNamesCache,
                contactAddresses = contactAddressesCache,
                calendarEvents = calendarEvents,
                keepListsSummary = keepSummaries,
                activeQuests = clairvoyanceQuestsCache,
                installedPebbleApps = appNames,
            ),
            fallbackGeminiKey = fallbackGemini,
            status = status,
        )
    }

    fun buildKnownPebbleAppNames(): List<String> {
        val out = LinkedHashSet<String>()
        out.add("Obelisk")
        LaunchpadProtocol.PRESETS.forEach { out.add(it.name) }
        launchpadModule.uiState.value.settings.savedApps.forEach {
            if (it.name.isNotBlank() && !it.name.startsWith("App ")) out.add(it.name)
        }
        return out.toList()
    }

    fun getStatusSnapshot(): ObeliskIntegrationStatus {
        val cvLinked = isClairvoyanceSignatureMatched()
        val hasGemini = !credentialStore.getQuestSourceToken(QuestLogModule.TOKEN_GEMINI).isNullOrBlank() ||
            !clairvoyanceGeminiKey.isNullOrBlank()
        return computeStatus(cvLinked = cvLinked, hasGemini = hasGemini)
    }

    private fun buildHealthSummary(): String? {
        val hl = healthLogModule.uiState.value
        val parts = mutableListOf<String>()
        if (hl.watchLastStress > 0) {
            parts.add("last stress ${hl.watchLastStress} (${HealthLogProtocol.stressLabel(hl.watchLastStress)})")
        }
        if (hl.watchRestingHr > 0) parts.add("resting HR ${hl.watchRestingHr} bpm")
        if (hl.watchBaselineRmssd > 0) parts.add("baseline HRV ${hl.watchBaselineRmssd} ms")
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    @SuppressLint("MissingPermission")
    private fun resolveBestCoords(): Pair<Double, Double>? {
        val hasFine = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarse = hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (hasFine || hasCoarse) {
            val lm = appContext.getSystemService(LocationManager::class.java)
            if (lm != null) {
                val best: Location? = listOf(
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER,
                ).mapNotNull { provider ->
                    runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
                }.maxByOrNull { it.time }
                if (best != null && (best.latitude != 0.0 || best.longitude != 0.0)) {
                    return best.latitude to best.longitude
                }
            }
        }
        questLogPrefs.load().homeLocation?.let { h ->
            if (h.lat != 0.0 || h.lon != 0.0) return h.lat to h.lon
        }
        val cvLat = clairvoyanceHomeLat
        val cvLon = clairvoyanceHomeLon
        if (cvLat != null && cvLon != null && (cvLat != 0.0 || cvLon != 0.0)) {
            return cvLat to cvLon
        }
        return null
    }

    private suspend fun refreshWeatherIfNeeded(now: Long, allowNetworkRefresh: Boolean): String? =
        weatherMutex.withLock {
            val cached = weatherCache
            if (!cached.isNullOrBlank() && now - weatherLastFetchMs < WEATHER_TTL_MS) {
                return cached
            }
            if (!allowNetworkRefresh) return cached
            val (lat, lon) = resolveBestCoords() ?: return cached

            val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=${"%.4f".format(Locale.US, lat)}" +
                "&longitude=${"%.4f".format(Locale.US, lon)}" +
                "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code" +
                "&temperature_unit=fahrenheit&wind_speed_unit=mph&timezone=auto&forecast_days=2"

            val summary = runCatching {
                val req = Request.Builder().url(url).get().build()
                weatherHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    val root = json.parseToJsonElement(body).jsonObject
                    val cur = root["current"]?.jsonObject ?: return@use null
                    val temp = cur["temperature_2m"]?.jsonPrimitive?.doubleOrNull?.roundToInt()
                    val feels = cur["apparent_temperature"]?.jsonPrimitive?.doubleOrNull?.roundToInt()
                    val wind = cur["wind_speed_10m"]?.jsonPrimitive?.doubleOrNull?.roundToInt()
                    val code = cur["weather_code"]?.jsonPrimitive?.intOrNull ?: 0
                    val daily = root["daily"]?.jsonObject
                    val hi = daily?.get("temperature_2m_max")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
                    val lo = daily?.get("temperature_2m_min")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
                    val pop = daily?.get("precipitation_probability_max")?.jsonArray?.firstOrNull()?.jsonPrimitive?.intOrNull
                    val tomHi = daily?.get("temperature_2m_max")?.jsonArray?.getOrNull(1)?.jsonPrimitive?.doubleOrNull?.roundToInt()
                    val tomLo = daily?.get("temperature_2m_min")?.jsonArray?.getOrNull(1)?.jsonPrimitive?.doubleOrNull?.roundToInt()
                    val tomCode = daily?.get("weather_code")?.jsonArray?.getOrNull(1)?.jsonPrimitive?.intOrNull

                    buildString {
                        if (temp != null) append("${temp}F ")
                        append(wmoCodeLabel(code))
                        if (feels != null && temp != null && feels != temp) append(", feels ${feels}F")
                        if (hi != null && lo != null) append(". High ${hi}F / Low ${lo}F")
                        if (pop != null && pop >= 10) append(", ${pop}% precip")
                        if (wind != null && wind >= 5) append(", wind ${wind} mph")
                        if (tomHi != null && tomLo != null && tomCode != null) {
                            append(". Tomorrow: ${wmoCodeLabel(tomCode)} ${tomHi}F/${tomLo}F")
                        }
                    }
                }
            }.getOrNull()

            if (!summary.isNullOrBlank()) {
                weatherCache = summary
                weatherLastFetchMs = now
            }
            weatherCache
        }

    private fun wmoCodeLabel(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mostly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55, 56, 57 -> "Drizzle"
        61, 63, 65, 66, 67, 80, 81, 82 -> "Rain"
        71, 73, 75, 77, 85, 86 -> "Snow"
        95, 96, 99 -> "Thunderstorm"
        else -> "Mixed skies"
    }

    private fun computeStatus(cvLinked: Boolean, hasGemini: Boolean): ObeliskIntegrationStatus {
        val nm = appContext.getSystemService(android.app.NotificationManager::class.java)
        return ObeliskIntegrationStatus(
            hasGeminiKey = hasGemini,
            hasClairvoyanceLink = cvLinked,
            hasSmsPerm = hasPerm(Manifest.permission.READ_SMS),
            hasContactsPerm = hasPerm(Manifest.permission.READ_CONTACTS),
            hasCalendarReadPerm = hasPerm(Manifest.permission.READ_CALENDAR),
            hasCalendarWritePerm = hasPerm(Manifest.permission.WRITE_CALENDAR),
            hasKeepSignedIn = keepRepository.isSignedIn(),
            hasDndPolicyAccess = nm?.isNotificationPolicyAccessGranted == true,
            cachedSmsCount = smsCache.size,
            cachedGmailCount = gmailCache.size,
        )
    }

    private fun hasPerm(perm: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, perm) == PackageManager.PERMISSION_GRANTED

    private fun isClairvoyanceSignatureMatched(): Boolean {
        val pm = appContext.packageManager
        val installed = runCatching { pm.getPackageInfo(RxDevSettingsPusher.CLAIRVOYANCE_PKG, 0) }.isSuccess
        if (!installed) return false
        return pm.checkSignatures(appContext.packageName, RxDevSettingsPusher.CLAIRVOYANCE_PKG) ==
            PackageManager.SIGNATURE_MATCH
    }

    private fun queryClairvoyanceContext(allowRefresh: Boolean) {
        runCatching {
            val extras = android.os.Bundle().apply {
                putBoolean("allow_refresh", allowRefresh)
            }
            val uri = Uri.parse("content://com.rxdev.clairvoyance.context")
            val res = appContext.contentResolver.call(uri, "get_context", null, extras) ?: return
            clairvoyanceLastPollMs = System.currentTimeMillis()
            val cvGmail = res.getStringArrayList("gmail_snippets").orEmpty()
            if (cvGmail.isNotEmpty()) {
                gmailCache = cvGmail
                gmailLastFetchMs = clairvoyanceLastPollMs
            }
            val cvSms = res.getStringArrayList("sms_snippets").orEmpty()
            if (smsCache.isEmpty() && cvSms.isNotEmpty()) {
                smsCache = cvSms
            }
            clairvoyanceQuestsCache = res.getStringArrayList("active_quests").orEmpty()
            res.getString("home_label")?.takeIf { it.isNotBlank() }?.let {
                clairvoyanceHomeLabel = it
            }
            if (res.containsKey("home_lat") && res.containsKey("home_lon")) {
                clairvoyanceHomeLat = res.getDouble("home_lat")
                clairvoyanceHomeLon = res.getDouble("home_lon")
            }
            res.getString("gemini_api_key")?.takeIf { it.isNotBlank() }?.let {
                clairvoyanceGeminiKey = it
            }
        }.onFailure { err ->
            Log.d(TAG, "Clairvoyance context provider unavailable: ${err.message}")
        }
    }

    private suspend fun refreshCoreGmailIfNeeded(now: Long, allowNetworkRefresh: Boolean): List<String> =
        gmailMutex.withLock {
            if (gmailCache.isNotEmpty() && now - gmailLastFetchMs < GMAIL_TTL_MS) {
                return gmailCache
            }
            if (!allowNetworkRefresh) return gmailCache
            val token = credentialStore.getQuestSourceToken(QuestLogModule.TOKEN_GMAIL)
                ?.takeIf { it.isNotBlank() } ?: return gmailCache
            val fetched = runCatching {
                geminiLocationClient.fetchRecentGmailSnippetsResult(token, maxMessages = 20).getOrNull()
            }.getOrNull()
            if (!fetched.isNullOrEmpty()) {
                gmailCache = fetched
                gmailLastFetchMs = now
            }
            gmailCache
        }

    private fun refreshContactsCache(now: Long) {
        val names = LinkedHashSet<String>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext() && names.size < 400) {
                    val name = c.getString(0)?.trim().orEmpty()
                    if (name.isNotEmpty()) names.add(name)
                }
            }
        }
        contactNamesCache = names.toList()
        contactAddressesCache = DeviceContextReader.fetchContactAddresses(appContext, maxEntries = 20)
        contactsLastScanMs = now
    }

    private suspend fun refreshSmsIfNeeded(now: Long): List<String> = smsMutex.withLock {
        if (!hasPerm(Manifest.permission.READ_SMS)) return smsCache
        if (smsCache.isNotEmpty() && now - smsLastScanMs < SMS_CACHE_TTL_MS) {
            return smsCache
        }
        val phoneMap = loadPhoneMap()
        val cutoffMs = now - 21L * 86_400_000L
        val incremental = smsCache.isNotEmpty() && smsLastDateMs > cutoffMs
        val queryCutoff = if (incremental) smsLastDateMs else cutoffMs
        val fmt = SimpleDateFormat("MMM d", Locale.US)

        val fresh = ArrayList<String>()
        var newestSeen = smsLastDateMs

        runCatching {
            val op = if (incremental) ">" else ">="
            appContext.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                "${Telephony.Sms.DATE} $op ? AND ${Telephony.Sms.TYPE} IN (?, ?)",
                arrayOf(
                    queryCutoff.toString(),
                    Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                    Telephony.Sms.MESSAGE_TYPE_SENT.toString(),
                ),
                "${Telephony.Sms.DATE} DESC",
            )?.use { c ->
                var scanned = 0
                while (c.moveToNext() && scanned < 1500 && fresh.size < 250) {
                    scanned++
                    val addr = c.getString(0).orEmpty().trim()
                    val body = c.getString(1).orEmpty().replace(Regex("\\s+"), " ").trim()
                    val dateMs = c.getLong(2)
                    val type = c.getInt(3)
                    if (dateMs > newestSeen) newestSeen = dateMs
                    if (body.length < 3 || isSpam(body)) continue
                    val contact = lookupPhone(phoneMap, addr)
                    if (phoneMap.isNotEmpty() && contact == null && !isPersonalNumber(addr)) continue
                    val isSent = type == Telephony.Sms.MESSAGE_TYPE_SENT
                    val senderLabel = contact ?: addr.ifEmpty { "Text" }
                    val prefix = if (isSent) "Me (to $senderLabel)" else senderLabel
                    fresh.add("[${fmt.format(Date(dateMs))}] $prefix: ${body.take(200)}")
                }
            }
        }

        if (incremental && fresh.isNotEmpty()) {
            val merged = (fresh + smsCache).distinct().take(250)
            smsCache = merged
        } else if (!incremental && fresh.isNotEmpty()) {
            smsCache = fresh.take(250)
        }
        smsLastDateMs = newestSeen
        smsLastScanMs = now
        smsCache
    }

    private fun loadPhoneMap(): Map<String, String> {
        if (!hasPerm(Manifest.permission.READ_CONTACTS)) return emptyMap()
        val map = HashMap<String, String>(256)
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ),
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val number = c.getString(0).orEmpty()
                    val name = c.getString(1)?.trim().orEmpty()
                    if (name.isEmpty()) continue
                    val digits = number.filter { it.isDigit() }
                    if (digits.length >= 7) {
                        map.putIfAbsent(digits.takeLast(10), name)
                    }
                }
            }
        }
        return map
    }

    private fun lookupPhone(map: Map<String, String>, addr: String): String? {
        if (map.isEmpty() || addr.isBlank()) return null
        val digits = addr.filter { it.isDigit() }
        if (digits.length < 7) return null
        return map[digits.takeLast(10)]
    }

    private fun isPersonalNumber(addr: String): Boolean {
        val digits = addr.filter { it.isDigit() }
        return digits.length in 7..15
    }

    private fun isSpam(body: String): Boolean {
        val lower = body.lowercase(Locale.US)
        return lower.contains("verification code") ||
            lower.contains("security code") ||
            lower.contains("one-time") ||
            lower.contains("otp") ||
            lower.contains("unsubscribe") ||
            lower.contains("reply stop") ||
            lower.contains("% off")
    }

    companion object {
        private const val TAG = "ObeliskContextIndex"
        private const val SMS_CACHE_TTL_MS = 2L * 60L * 1000L
        private const val CONTACTS_TTL_MS = 10L * 60L * 1000L
        private const val GMAIL_TTL_MS = 10L * 60L * 1000L
        private const val WEATHER_TTL_MS = 15L * 60L * 1000L
        private const val CLAIRVOYANCE_POLL_TTL_MS = 60L * 1000L
    }
}
