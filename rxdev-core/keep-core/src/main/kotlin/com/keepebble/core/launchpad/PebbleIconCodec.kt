package com.keepebble.core.launchpad

import java.util.ArrayDeque

/**
 * Encodes/decodes 20×20 Pebble 64-color indexed icons with 16-entry palette:
 *   byte 0: width (20)
 *   byte 1: height (20)
 *   bytes 2..17: 16-entry GColor8 palette (index 0 = 0x00 transparent; 1..15 = 0xC0..0xFF)
 *   bytes 18..217: 200 packed pixel bytes (high nibble = even x, low nibble = odd x)
 */
object PebbleIconCodec {
    private const val W = LaunchpadProtocol.CUSTOM_ICON_W
    private const val H = LaunchpadProtocol.CUSTOM_ICON_H
    private const val PAL_LEN = LaunchpadProtocol.CUSTOM_ICON_PALETTE_LEN
    private const val PIXELS = W * H
    private const val HEADER = 2 + PAL_LEN

    fun isValidCustomIcon(bytes: ByteArray?): Boolean {
        return bytes != null &&
            bytes.size == LaunchpadProtocol.CUSTOM_ICON_BYTES &&
            (bytes[0].toInt() and 0xFF) == W &&
            (bytes[1].toInt() and 0xFF) == H
    }

    fun encodeArgb20x20(argbPixels: IntArray): ByteArray {
        require(argbPixels.size == PIXELS) { "Expected $PIXELS pixels, got ${argbPixels.size}" }

        val stripBg = computeMonochromeWhiteStripMask(argbPixels)
        val quantized = IntArray(PIXELS) { idx ->
            val p = argbPixels[idx]
            val a = (p ushr 24) and 0xFF
            if (a < 96 || stripBg[idx]) {
                0
            } else {
                LaunchpadProtocol.argbToPebbleColor8(p).toInt()
            }
        }

        // Count opaque color frequencies to build top-15 palette
        val freq = HashMap<Int, Int>()
        for (c in quantized) {
            if (c != 0) freq[c] = (freq[c] ?: 0) + 1
        }

        val topColors = freq.entries
            .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
            .take(PAL_LEN - 1)
            .map { it.key }

        val out = ByteArray(LaunchpadProtocol.CUSTOM_ICON_BYTES)
        out[0] = W.toByte()
        out[1] = H.toByte()
        out[2] = 0x00 // index 0 = transparent

        val colorToIdx = HashMap<Int, Int>(topColors.size)
        for (i in topColors.indices) {
            val palIdx = i + 1
            out[2 + palIdx] = topColors[i].toByte()
            colorToIdx[topColors[i]] = palIdx
        }

        val indices = IntArray(PIXELS) { idx ->
            val c = quantized[idx]
            if (c == 0) {
                0
            } else {
                colorToIdx[c] ?: nearestPaletteIndex(c, topColors)
            }
        }

        for (i in 0 until PIXELS step 2) {
            val hi = indices[i] and 0x0F
            val lo = indices[i + 1] and 0x0F
            out[HEADER + (i ushr 1)] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun decodeToArgb20x20(bytes: ByteArray): IntArray? {
        if (!isValidCustomIcon(bytes)) return null
        val palette = IntArray(PAL_LEN)
        palette[0] = 0
        for (i in 1 until PAL_LEN) {
            val raw = bytes[2 + i].toInt() and 0xFF
            palette[i] = if (raw == 0) 0 else LaunchpadProtocol.pebbleColor8ToArgb((raw or 0xC0).toUByte())
        }
        val pixels = IntArray(PIXELS)
        for (i in 0 until PIXELS step 2) {
            val packed = bytes[HEADER + (i ushr 1)].toInt() and 0xFF
            pixels[i] = palette[(packed ushr 4) and 0x0F]
            pixels[i + 1] = palette[packed and 0x0F]
        }
        return pixels
    }

    private fun isNearWhiteOpaque(p: Int): Boolean {
        val a = (p ushr 24) and 0xFF
        val r = (p ushr 16) and 0xFF
        val g = (p ushr 8) and 0xFF
        val b = p and 0xFF
        return a >= 200 && r >= 240 && g >= 240 && b >= 240
    }

    /**
     * Strips connected near-white backgrounds ONLY when all 4 corners are opaque near-white
     * and the foreground uses <= 3 unique quantized Pebble colors (so crisp black-on-white
     * line-art icons float cleanly on parchment while full-color badges keep their white frame).
     */
    private fun computeMonochromeWhiteStripMask(argbPixels: IntArray): BooleanArray {
        val mask = BooleanArray(PIXELS)
        val corners = intArrayOf(0, W - 1, (H - 1) * W, H * W - 1)
        if (!corners.all { isNearWhiteOpaque(argbPixels[it]) }) return mask

        val nonWhiteColors = HashSet<Int>()
        for (p in argbPixels) {
            val a = (p ushr 24) and 0xFF
            if (a >= 96 && !isNearWhiteOpaque(p)) {
                nonWhiteColors.add(LaunchpadProtocol.argbToPebbleColor8(p).toInt())
                if (nonWhiteColors.size > 3) return mask
            }
        }
        if (nonWhiteColors.isEmpty()) return mask

        val queue = ArrayDeque<Int>()
        for (c in corners) {
            if (!mask[c]) {
                mask[c] = true
                queue.add(c)
            }
        }
        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            val x = idx % W
            val y = idx / W
            if (x > 0) tryEnqueue(idx - 1, argbPixels, mask, queue)
            if (x + 1 < W) tryEnqueue(idx + 1, argbPixels, mask, queue)
            if (y > 0) tryEnqueue(idx - W, argbPixels, mask, queue)
            if (y + 1 < H) tryEnqueue(idx + W, argbPixels, mask, queue)
        }
        return mask
    }

    private fun tryEnqueue(idx: Int, argbPixels: IntArray, mask: BooleanArray, queue: ArrayDeque<Int>) {
        if (!mask[idx] && isNearWhiteOpaque(argbPixels[idx])) {
            mask[idx] = true
            queue.add(idx)
        }
    }

    private fun nearestPaletteIndex(color8: Int, palette: List<Int>): Int {
        if (palette.isEmpty()) return 0
        val r0 = ((color8 ushr 4) and 0x03) * 85
        val g0 = ((color8 ushr 2) and 0x03) * 85
        val b0 = (color8 and 0x03) * 85
        var bestIdx = 1
        var bestDist = Int.MAX_VALUE
        for (i in palette.indices) {
            val c = palette[i]
            val r = ((c ushr 4) and 0x03) * 85
            val g = ((c ushr 2) and 0x03) * 85
            val b = (c and 0x03) * 85
            val dr = r0 - r
            val dg = g0 - g
            val db = b0 - b
            val d = dr * dr + dg * dg + db * db
            if (d < bestDist) {
                bestDist = d
                bestIdx = i + 1
            }
        }
        return bestIdx
    }
}
