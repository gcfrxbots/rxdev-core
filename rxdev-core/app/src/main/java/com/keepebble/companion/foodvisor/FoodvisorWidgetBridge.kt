package com.keepebble.companion.foodvisor

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.TextView
import com.keepebble.core.foodvisor.FoodvisorCalorieParser
import com.keepebble.core.foodvisor.FoodvisorCalorieReading
import com.keepebble.core.foodvisor.FoodvisorObservedNode
import com.keepebble.core.foodvisor.FoodvisorProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Off-screen AppWidgetHost bridge that hosts Foodvisor's Android home-screen widget inside
 * RxDev Core so remaining daily calories update completely silently — even with the phone screen off
 * and without ever opening Foodvisor.
 */
class FoodvisorWidgetBridge(
    context: Context,
    private val prefs: FoodvisorPreferences,
    private val scope: CoroutineScope,
    private val geminiApiKeyProvider: () -> String?,
    private val onReadingCaptured: (reading: FoodvisorCalorieReading, rawTokens: String, bitmapHash: String?) -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(appContext)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var listening = false

    @Volatile
    private var hostView: ReaderAppWidgetHostView? = null

    private val widgetHost: AppWidgetHost = object : AppWidgetHost(appContext, HOST_ID) {
        override fun onCreateView(
            context: Context,
            appWidgetId: Int,
            appWidget: AppWidgetProviderInfo?,
        ): AppWidgetHostView = ReaderAppWidgetHostView(context) { view ->
            inspectHostView(view)
        }
    }

    fun listFoodvisorWidgetProviders(): List<AppWidgetProviderInfo> {
        return runCatching {
            appWidgetManager.installedProviders.filter { info ->
                info.provider.packageName.equals(FoodvisorProtocol.FOODVISOR_PACKAGE, ignoreCase = true)
            }
        }.getOrDefault(emptyList())
    }

    fun allocateWidgetId(): Int = widgetHost.allocateAppWidgetId()

    fun deleteWidgetId(appWidgetId: Int) {
        if (appWidgetId >= 0) {
            runCatching { widgetHost.deleteAppWidgetId(appWidgetId) }
        }
    }

    fun tryBindSilently(appWidgetId: Int, provider: ComponentName): Boolean = runCatching {
        appWidgetManager.bindAppWidgetIdIfAllowed(appWidgetId, provider)
    }.getOrDefault(false)

    fun buildBindIntent(appWidgetId: Int, provider: ComponentName): Intent =
        Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
        }

    fun startIfBound() {
        val cfg = prefs.load()
        if (cfg.boundWidgetId >= 0) {
            attachBoundWidget(cfg.boundWidgetId)
        }
    }

    fun attachBoundWidget(appWidgetId: Int) {
        mainHandler.post {
            val info = runCatching { appWidgetManager.getAppWidgetInfo(appWidgetId) }.getOrNull()
            if (info == null) {
                Log.w(TAG, "Bound widget id=$appWidgetId no longer exists")
                return@post
            }
            if (!listening) {
                runCatching { widgetHost.startListening() }
                    .onSuccess { listening = true }
                    .onFailure { Log.w(TAG, "startListening failed", it) }
            }
            val view = runCatching {
                widgetHost.createView(appContext, appWidgetId, info) as? ReaderAppWidgetHostView
            }.onFailure { Log.w(TAG, "createView failed", it) }.getOrNull() ?: return@post
            hostView = view
            inspectHostView(view)
            requestWidgetRefresh()
        }
    }

    fun unbindWidget() {
        val curId = prefs.load().boundWidgetId
        mainHandler.post {
            hostView = null
            if (curId >= 0) {
                deleteWidgetId(curId)
            }
            if (listening) {
                runCatching { widgetHost.stopListening() }
                listening = false
            }
        }
    }

    fun requestWidgetRefresh() {
        val cfg = prefs.load()
        if (cfg.boundWidgetId < 0) return
        val info = runCatching { appWidgetManager.getAppWidgetInfo(cfg.boundWidgetId) }.getOrNull()
        if (info != null) {
            runCatching {
                val updateIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
                    component = info.provider
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(cfg.boundWidgetId))
                }
                appContext.sendBroadcast(updateIntent)
            }.onFailure { err ->
                Log.d(TAG, "Widget refresh broadcast skipped: ${err.message}")
            }
        }
        mainHandler.post {
            hostView?.let { inspectHostView(it) }
        }
    }

    private fun inspectHostView(view: AppWidgetHostView) {
        val nodes = ArrayList<FoodvisorObservedNode>()
        val rootW = view.width.takeIf { it > 0 } ?: OFFSCREEN_WIDTH_PX
        val rootH = view.height.takeIf { it > 0 } ?: OFFSCREEN_HEIGHT_PX
        collectViewNodes(view, rootW, rootH, nodes)

        val rawSummary = nodes
            .flatMap { listOfNotNull(it.text.takeIf(String::isNotBlank), it.contentDescription.takeIf(String::isNotBlank)) }
            .distinct()
            .joinToString(" | ")
            .take(500)

        val parsed = FoodvisorCalorieParser.parseWidgetNodes(nodes)
        if (parsed != null) {
            Log.i(TAG, "Widget parsed remaining=${parsed.remainingKcal} eaten=${parsed.eatenKcal} goal=${parsed.goalKcal}")
            onReadingCaptured(parsed, rawSummary, null)
            return
        }

        // Bitmap-only widget fallback: render off-screen and run Gemini Flash Lite ONLY if bitmap changed.
        val apiKey = geminiApiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            if (rawSummary.isNotBlank()) {
                prefs.update { it.copy(lastRawTokens = "[widget text] $rawSummary") }
            }
            return
        }

        val bitmap = renderOffscreenBitmap(view) ?: return
        val pngBytes = ByteArrayOutputStream().use { baos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 90, baos)
            baos.toByteArray()
        }
        bitmap.recycle()
        val hash = sha256Hex(pngBytes)
        if (hash == prefs.load().lastWidgetBitmapHash) {
            return
        }

        scope.launch(Dispatchers.IO) {
            val ocrReading = extractCaloriesWithGeminiVision(apiKey, pngBytes)
            if (ocrReading != null) {
                Log.i(TAG, "Widget Vision parsed remaining=${ocrReading.remainingKcal}")
                onReadingCaptured(ocrReading, "[widget vision] ${ocrReading.remainingKcal} kcal", hash)
            } else {
                prefs.update { it.copy(lastWidgetBitmapHash = hash, lastRawTokens = "[widget vision] no reading found") }
            }
        }
    }

    private fun renderOffscreenBitmap(view: View): Bitmap? = runCatching {
        val wSpec = View.MeasureSpec.makeMeasureSpec(OFFSCREEN_WIDTH_PX, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(OFFSCREEN_HEIGHT_PX, View.MeasureSpec.EXACTLY)
        view.measure(wSpec, hSpec)
        view.layout(0, 0, OFFSCREEN_WIDTH_PX, OFFSCREEN_HEIGHT_PX)
        val bmp = Bitmap.createBitmap(OFFSCREEN_WIDTH_PX, OFFSCREEN_HEIGHT_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        view.draw(canvas)
        bmp
    }.onFailure { err ->
        Log.w(TAG, "Offscreen widget render failed: ${err.message}")
    }.getOrNull()

    private fun extractCaloriesWithGeminiVision(apiKey: String, pngBytes: ByteArray): FoodvisorCalorieReading? {
        return runCatching {
            val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)
            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray()
                                .put(
                                    JSONObject().put(
                                        "text",
                                        "Read this Foodvisor nutrition widget image and reply with ONLY JSON: " +
                                            "{\"remaining\": <int or null>, \"eaten\": <int or null>, \"goal\": <int or null>, \"burned\": <int or null>}. " +
                                            "Use a negative integer for remaining if over budget.",
                                    ),
                                )
                                .put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject()
                                            .put("mimeType", "image/png")
                                            .put("data", b64),
                                    ),
                                ),
                        ),
                    ),
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.0)
                        .put("maxOutputTokens", 120)
                        .put("responseMimeType", "application/json"),
                )
            }

            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-lite:generateContent?key=$apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string() ?: return@use null
                val root = JSONObject(body)
                val text = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    ?.trim()
                    .orEmpty()
                if (text.isEmpty()) return@use null
                val parsed = JSONObject(text)
                if (parsed.isNull("remaining")) return@use null
                val rem = parsed.getInt("remaining")
                if (rem !in -9999..9999) return@use null
                FoodvisorCalorieReading(
                    remainingKcal = rem,
                    goalKcal = if (parsed.isNull("goal")) 0 else parsed.optInt("goal", 0).coerceIn(0, 9999),
                    eatenKcal = if (parsed.isNull("eaten")) 0 else parsed.optInt("eaten", 0).coerceIn(0, 9999),
                    burnedKcal = if (parsed.isNull("burned")) 0 else parsed.optInt("burned", 0).coerceIn(0, 5000),
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Gemini widget vision extraction failed: ${err.message}")
        }.getOrNull()
    }

    private fun collectViewNodes(
        view: View,
        rootW: Int,
        rootH: Int,
        out: MutableList<FoodvisorObservedNode>,
    ) {
        val text = (view as? TextView)?.text?.toString()?.trim().orEmpty()
        val desc = view.contentDescription?.toString()?.trim().orEmpty()
        val idName = if (view.id != View.NO_ID) {
            runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("")
        } else {
            ""
        }

        if (text.isNotEmpty() || desc.isNotEmpty()) {
            val loc = IntArray(2)
            view.getLocationInWindow(loc)
            val cx = ((loc[0] + view.width / 2f) / rootW.toFloat()).coerceIn(0f, 1f)
            val cy = ((loc[1] + view.height / 2f) / rootH.toFloat()).coerceIn(0f, 1f)
            out.add(
                FoodvisorObservedNode(
                    text = text,
                    contentDescription = desc,
                    viewId = idName,
                    centerXFrac = cx,
                    centerYFrac = cy,
                    heightPx = view.height,
                ),
            )
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectViewNodes(view.getChildAt(i), rootW, rootH, out)
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = "0123456789abcdef"
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    private class ReaderAppWidgetHostView(
        context: Context,
        private val onUpdated: (AppWidgetHostView) -> Unit,
    ) : AppWidgetHostView(context) {
        override fun updateAppWidget(remoteViews: RemoteViews?) {
            super.updateAppWidget(remoteViews)
            post { onUpdated(this) }
        }
    }

    companion object {
        private const val TAG = "FoodvisorWidget"
        private const val HOST_ID = 0x46565352 // "FVSR"
        private const val OFFSCREEN_WIDTH_PX = 420
        private const val OFFSCREEN_HEIGHT_PX = 220
    }
}
