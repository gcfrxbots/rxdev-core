package com.keepebble.companion.launchpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.keepebble.core.launchpad.LaunchpadProtocol
import com.keepebble.core.launchpad.PebbleIconCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

object AndroidIconLoader {
    private const val MAX_ICON_DOWNLOAD_BYTES = 256 * 1024
    private const val W = LaunchpadProtocol.CUSTOM_ICON_W
    private const val H = LaunchpadProtocol.CUSTOM_ICON_H

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    fun decodePngToCustomIcon(pngBytes: ByteArray): ByteArray? {
        if (pngBytes.isEmpty()) return null
        val src = runCatching { BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size) }.getOrNull()
            ?: return null
        var dst: Bitmap? = null
        return try {
            if (src.width <= 0 || src.height <= 0) return null
            val pixels = IntArray(W * H)
            if (src.width == W && src.height == H) {
                src.getPixels(pixels, 0, W, 0, 0, W, H)
            } else {
                dst = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(dst)
                val scale = minOf(W.toFloat() / src.width.toFloat(), H.toFloat() / src.height.toFloat())
                val drawW = src.width * scale
                val drawH = src.height * scale
                val left = (W - drawW) / 2f
                val top = (H - drawH) / 2f
                val paint = Paint(if (src.width > 32 || src.height > 32) Paint.FILTER_BITMAP_FLAG else 0)
                canvas.drawBitmap(src, null, RectF(left, top, left + drawW, top + drawH), paint)
                dst.getPixels(pixels, 0, W, 0, 0, W, H)
            }
            PebbleIconCodec.encodeArgb20x20(pixels)
        } catch (_: Throwable) {
            null
        } finally {
            dst?.recycle()
            src.recycle()
        }
    }

    fun loadBundledRxDevIcon(context: Context, uuid: String): ByteArray? {
        val assetPath = "launchpad_icons/${uuid.trim().lowercase()}.png"
        return runCatching {
            context.assets.open(assetPath).use { inp ->
                decodePngToCustomIcon(inp.readBytes())
            }
        }.getOrNull()
    }

    suspend fun downloadIconFromUrl(url: String): ByteArray? = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return@withContext null
        try {
            val req = Request.Builder().url(trimmed).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val stream = resp.body?.byteStream() ?: return@withContext null
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_ICON_DOWNLOAD_BYTES) return@withContext null
                    out.write(buf, 0, read)
                }
                decodePngToCustomIcon(out.toByteArray())
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    fun toBase64(bytes: ByteArray?): String? {
        if (!PebbleIconCodec.isValidCustomIcon(bytes)) return null
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun fromBase64(b64: String?): ByteArray? {
        if (b64.isNullOrBlank()) return null
        return runCatching {
            val raw = Base64.decode(b64, Base64.NO_WRAP)
            if (PebbleIconCodec.isValidCustomIcon(raw)) raw else null
        }.getOrNull()
    }

    fun decodeCustomIconBitmap(b64: String?): ImageBitmap? {
        val bytes = fromBase64(b64) ?: return null
        val pixels = PebbleIconCodec.decodeToArgb20x20(bytes) ?: return null
        return runCatching {
            Bitmap.createBitmap(pixels, W, H, Bitmap.Config.ARGB_8888).asImageBitmap()
        }.getOrNull()
    }
}
