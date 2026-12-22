package com.keepebble.core.shutterbeam

import java.io.ByteArrayOutputStream
import kotlin.math.abs

data class EncodedChunk(
    val flags: UByte,
    val data: ByteArray,
)

data class EncodedFrame(
    val frameId: UShort,
    val baseFlags: UByte,
    val chunks: List<EncodedChunk>,
    val dirtyTileCount: Int,
    val totalBytes: Int,
    val hasPendingDirtyTiles: Boolean = false,
)

/**
 * Pure Kotlin stateful viewfinder frame encoder targeting Pebble Time 2 (emery).
 *
 * Improvements for high-FPS smooth streaming (>= 3 FPS over 8 KB/s BLE):
 * - Native 256-color micro-dither mode (`FLAG_COLOR256`): 2x2 sub-pixel checkerboards
 *   produce 6x7x6 + 4 neutral shadow levels with smooth gradients and zero temporal shimmer.
 * - Multi-codec tile compression: picks the smallest of `CODEC_SOLID` (1 B),
 *   `CODEC_PAL2` (2-color 1bpp), `CODEC_PACKBITS`, `CODEC_PAL4` (exact or 4-color local
 *   perceptual palette quantization, 52 B half-res / 99 B hi-res), and `CODEC_PACK6`.
 * - Perceptual dirty-tile scoring + byte-budgeted progressive scheduling: updates the
 *   highest-motion tiles first within `maxFrameBytes`, preserving unsent tile state so
 *   queued regions refine automatically on subsequent frames.
 */
class ShutterbeamFrameEncoder {
    private var sentTiles: Array<ByteArray>? = null
    private var sentRgb: Array<IntArray>? = null
    private var tileAge: IntArray = IntArray(0)
    private var prevHiRes: Boolean = false
    private var prevGray2Bit: Boolean = false
    private var prevColor256: Boolean = false
    private var frameCounter: Int = 0
    private var scratchSharpened: IntArray = IntArray(0)

    // Reusable per-tile quantization scratch buffers (single-writer encoder)
    private val scratchUniqCodes = IntArray(256)
    private val scratchUniqCounts = IntArray(256)
    private val scratchUniqR = IntArray(256)
    private val scratchUniqG = IntArray(256)
    private val scratchUniqB = IntArray(256)
    private val scratchCodeToPal = IntArray(256)
    private val scratchUniqueQuick = IntArray(9)

    fun reset() {
        sentTiles = null
        sentRgb = null
        tileAge = IntArray(0)
    }

    private class ScoredTile(
        val tileIdx: Int,
        val tileBytes: ByteArray,
        val tileRgb: IntArray,
        val avgDiff: Int,
        val priority: Int,
    )

    fun encodeFrame(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        hiRes: Boolean,
        grayscale2Bit: Boolean,
        color256: Boolean = (!hiRes && !grayscale2Bit),
        sharpen: Boolean = false,
        forceKeyframe: Boolean = false,
        maxChunkBytes: Int = ShutterbeamProtocol.MAX_TILE_CHUNK_BYTES,
        maxFrameBytes: Int = 2400,
        noiseFloorPerPixel: Int = 10,
    ): EncodedFrame {
        val targetW = if (hiRes) ShutterbeamProtocol.EMERY_WIDTH else ShutterbeamProtocol.HALF_WIDTH
        val targetH = if (hiRes) ShutterbeamProtocol.EMERY_HEIGHT else ShutterbeamProtocol.HALF_HEIGHT
        require(width == targetW && height == targetH) {
            "Expected ${targetW}x${targetH} pixels, got ${width}x${height}"
        }
        require(argbPixels.size >= width * height) {
            "Pixel buffer too small: ${argbPixels.size} < ${width * height}"
        }

        val useColor256 = color256 && !hiRes && !grayscale2Bit
        val cols = if (hiRes) ShutterbeamProtocol.HI_COLS else ShutterbeamProtocol.HALF_COLS
        val rows = if (hiRes) ShutterbeamProtocol.HI_ROWS else ShutterbeamProtocol.HALF_ROWS
        val tileW = if (hiRes) ShutterbeamProtocol.HI_TILE_W else ShutterbeamProtocol.HALF_TILE_W
        val tileH = if (hiRes) ShutterbeamProtocol.HI_TILE_H else ShutterbeamProtocol.HALF_TILE_H
        val tileCount = cols * rows
        val pixelCount = tileW * tileH
        val rawTileSize = if (grayscale2Bit) (pixelCount + 3) / 4 else pixelCount

        val existingSentTiles = sentTiles
        val existingSentRgb = sentRgb
        val isKeyframe = forceKeyframe ||
            existingSentTiles == null ||
            existingSentRgb == null ||
            existingSentTiles.size != tileCount ||
            tileAge.size != tileCount ||
            prevHiRes != hiRes ||
            prevGray2Bit != grayscale2Bit ||
            prevColor256 != useColor256

        if (isKeyframe) {
            sentTiles = Array(tileCount) { ByteArray(rawTileSize) }
            sentRgb = Array(tileCount) { IntArray(pixelCount) }
            tileAge = IntArray(tileCount)
            prevHiRes = hiRes
            prevGray2Bit = grayscale2Bit
            prevColor256 = useColor256
        }

        val prevTilesRef = sentTiles!!
        val prevRgbRef = sentRgb!!

        val sourcePixels = if (sharpen && !grayscale2Bit) {
            sharpenFrameInto(argbPixels, width, height)
        } else {
            argbPixels
        }

        val dirtyCandidates = ArrayList<ScoredTile>(tileCount)

        for (ty in 0 until rows) {
            val baseY = ty * tileH
            for (tx in 0 until cols) {
                val tileIdx = ty * cols + tx
                val baseX = tx * tileW
                val tileBuf = ByteArray(rawTileSize)
                val tileRgb = IntArray(pixelCount)

                if (grayscale2Bit) {
                    var packed = 0
                    var bitShift = 6
                    var outIdx = 0
                    var rgbIdx = 0
                    for (dy in 0 until tileH) {
                        val y = baseY + dy
                        val rowOff = y * width + baseX
                        for (dx in 0 until tileW) {
                            val enhanced = enhancePixel(sourcePixels[rowOff + dx])
                            tileRgb[rgbIdx++] = enhanced
                            val q = quantizeRgbToGray2Bit(enhanced, baseX + dx, y)
                            packed = packed or (q shl bitShift)
                            bitShift -= 2
                            if (bitShift < 0) {
                                tileBuf[outIdx++] = packed.toByte()
                                packed = 0
                                bitShift = 6
                            }
                        }
                    }
                    if (bitShift != 6) {
                        tileBuf[outIdx] = packed.toByte()
                    }
                } else if (useColor256) {
                    var outIdx = 0
                    for (dy in 0 until tileH) {
                        val y = baseY + dy
                        val rowOff = y * width + baseX
                        for (dx in 0 until tileW) {
                            val enhanced = enhancePixel(sourcePixels[rowOff + dx])
                            tileRgb[outIdx] = enhanced
                            tileBuf[outIdx] = quantizeRgbToColor256(enhanced, baseX + dx, y)
                            outIdx++
                        }
                    }
                } else {
                    var outIdx = 0
                    for (dy in 0 until tileH) {
                        val y = baseY + dy
                        val rowOff = y * width + baseX
                        for (dx in 0 until tileW) {
                            val enhanced = enhancePixel(sourcePixels[rowOff + dx])
                            tileRgb[outIdx] = enhanced
                            tileBuf[outIdx] = quantizeRgbToGColor8(enhanced, baseX + dx, y)
                            outIdx++
                        }
                    }
                }

                if (isKeyframe) {
                    dirtyCandidates.add(
                        ScoredTile(
                            tileIdx = tileIdx,
                            tileBytes = tileBuf,
                            tileRgb = tileRgb,
                            avgDiff = 255,
                            priority = 10_000 - tileIdx,
                        ),
                    )
                } else {
                    val prevTile = prevTilesRef[tileIdx]
                    if (!tileBuf.contentEquals(prevTile)) {
                        val prevRgbTile = prevRgbRef[tileIdx]
                        var totalAbsDiff = 0
                        var maxPxDiff = 0
                        for (i in 0 until pixelCount) {
                            val c1 = tileRgb[i]
                            val c2 = prevRgbTile[i]
                            val d = abs(((c1 ushr 16) and 0xFF) - ((c2 ushr 16) and 0xFF)) +
                                abs(((c1 ushr 8) and 0xFF) - ((c2 ushr 8) and 0xFF)) +
                                abs((c1 and 0xFF) - (c2 and 0xFF))
                            totalAbsDiff += d
                            if (d > maxPxDiff) maxPxDiff = d
                        }
                        val avgDiff = totalAbsDiff / pixelCount
                        val isDirty = avgDiff >= noiseFloorPerPixel || maxPxDiff >= 30
                        if (isDirty) {
                            val age = tileAge[tileIdx] + 1
                            dirtyCandidates.add(
                                ScoredTile(
                                    tileIdx = tileIdx,
                                    tileBytes = tileBuf,
                                    tileRgb = tileRgb,
                                    avgDiff = avgDiff,
                                    priority = avgDiff * 4 + age * 6,
                                ),
                            )
                        }
                    }
                }
            }
        }

        if (!isKeyframe && dirtyCandidates.isNotEmpty()) {
            dirtyCandidates.sortByDescending { it.priority }
        }

        frameCounter = (frameCounter + 1) and 0xFFFF
        if (frameCounter == 0) frameCounter = 1
        val frameId = frameCounter.toUShort()

        var baseFlags: UByte = 0u
        if (hiRes) baseFlags = baseFlags or ShutterbeamProtocol.FLAG_HI_RES
        if (grayscale2Bit) baseFlags = baseFlags or ShutterbeamProtocol.FLAG_GRAYSCALE_2BIT
        if (useColor256) baseFlags = baseFlags or ShutterbeamProtocol.FLAG_COLOR256
        if (isKeyframe) baseFlags = baseFlags or ShutterbeamProtocol.FLAG_KEYFRAME

        if (dirtyCandidates.isEmpty()) {
            return EncodedFrame(
                frameId = frameId,
                baseFlags = baseFlags,
                chunks = emptyList(),
                dirtyTileCount = 0,
                totalBytes = 0,
                hasPendingDirtyTiles = false,
            )
        }

        val effectiveBudget = when {
            isKeyframe && !hiRes -> Int.MAX_VALUE
            isKeyframe -> maxOf(maxFrameBytes, 4500)
            else -> maxFrameBytes.coerceAtLeast(256)
        }

        val selectedRecords = ArrayList<ByteArray>(dirtyCandidates.size)
        val sentIndices = HashSet<Int>(dirtyCandidates.size * 2)
        var runningBytes = 0

        for (candidate in dirtyCandidates) {
            val encodedTile = encodeTileRecord(
                tileIdx = candidate.tileIdx,
                rawTile = candidate.tileBytes,
                grayscale2Bit = grayscale2Bit,
                color256 = useColor256,
            )

            if (selectedRecords.isNotEmpty() && runningBytes + encodedTile.size > effectiveBudget) {
                continue
            }

            selectedRecords.add(encodedTile)
            sentIndices.add(candidate.tileIdx)
            runningBytes += encodedTile.size

            // Commit transmitted state so unsent dirty tiles retain stale reference & catch up next frame
            prevTilesRef[candidate.tileIdx] = candidate.tileBytes
            prevRgbRef[candidate.tileIdx] = candidate.tileRgb
            tileAge[candidate.tileIdx] = 0
        }

        // Age any dirty tiles that exceeded this frame's byte budget so they gain priority next frame
        var hasPending = false
        for (candidate in dirtyCandidates) {
            if (!sentIndices.contains(candidate.tileIdx)) {
                tileAge[candidate.tileIdx] = tileAge[candidate.tileIdx] + 1
                hasPending = true
            }
        }

        val rawChunks = ArrayList<ByteArray>()
        var current = ByteArrayOutputStream(maxChunkBytes)
        for (rec in selectedRecords) {
            if (current.size() > 0 && current.size() + rec.size > maxChunkBytes) {
                rawChunks.add(current.toByteArray())
                current = ByteArrayOutputStream(maxChunkBytes)
            }
            current.write(rec)
        }
        if (current.size() > 0) {
            rawChunks.add(current.toByteArray())
        }

        var totalBytes = 0
        val chunks = rawChunks.mapIndexed { idx, bytes ->
            totalBytes += bytes.size
            val chunkFlags = if (idx == rawChunks.lastIndex) {
                baseFlags or ShutterbeamProtocol.FLAG_LAST_CHUNK
            } else {
                baseFlags
            }
            EncodedChunk(flags = chunkFlags, data = bytes)
        }

        return EncodedFrame(
            frameId = frameId,
            baseFlags = baseFlags,
            chunks = chunks,
            dirtyTileCount = selectedRecords.size,
            totalBytes = totalBytes,
            hasPendingDirtyTiles = hasPending,
        )
    }

    private fun encodeTileRecord(
        tileIdx: Int,
        rawTile: ByteArray,
        grayscale2Bit: Boolean,
        color256: Boolean,
    ): ByteArray {
        if (grayscale2Bit) {
            val firstByte = rawTile[0]
            var isSolidByte = true
            for (i in 1 until rawTile.size) {
                if (rawTile[i] != firstByte) {
                    isSolidByte = false
                    break
                }
            }
            val bVal = firstByte.toInt() and 0xFF
            val q0 = (bVal ushr 6) and 0x03
            val repeatedQ = (q0 shl 6) or (q0 shl 4) or (q0 shl 2) or q0
            if (isSolidByte && bVal == repeatedQ) {
                return buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_SOLID, byteArrayOf(q0.toByte()))
            }
            val rle = packBitsEncode(rawTile)
            return if (rle.size < rawTile.size) {
                buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PACKBITS, rle)
            } else {
                buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_RAW, rawTile)
            }
        }

        // Analyze unique palette values in rawTile (up to 8 exact)
        val unique = scratchUniqueQuick
        var uniqueCount = 0
        for (b in rawTile) {
            val v = b.toInt() and 0xFF
            var found = false
            for (u in 0 until uniqueCount) {
                if (unique[u] == v) {
                    found = true
                    break
                }
            }
            if (!found) {
                if (uniqueCount < 9) {
                    unique[uniqueCount++] = v
                } else {
                    uniqueCount = 9
                    break
                }
            }
        }

        if (uniqueCount == 1) {
            return buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_SOLID, byteArrayOf(unique[0].toByte()))
        }

        if (uniqueCount == 2) {
            val pal2 = encodePal2(rawTile, unique[0], unique[1])
            return buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PAL2, pal2)
        }

        val rle = packBitsEncode(rawTile)
        if (uniqueCount <= 4) {
            val pal4Exact = encodePal4Exact(rawTile, unique, uniqueCount)
            return if (rle.size < pal4Exact.size) {
                buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PACKBITS, rle)
            } else {
                buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PAL4, pal4Exact)
            }
        }

        if (uniqueCount <= 8) {
            val pal8Exact = encodePal8Exact(rawTile, unique, uniqueCount)
            return if (rle.size < pal8Exact.size) {
                buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PACKBITS, rle)
            } else {
                buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PAL8, pal8Exact)
            }
        }

        // For rich tiles (>8 colors): use CODEC_PACKBITS if strictly smaller than PAL4
        val pal4Size = 4 + (rawTile.size + 3) / 4
        if (rle.size <= pal4Size) {
            return buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PACKBITS, rle)
        }

        val (pal4Payload, pal4AvgErrSq) = encodePalNQuantized(rawTile, color256, k = 4)
        if (pal4AvgErrSq > 260) {
            val (pal8Payload, _) = encodePalNQuantized(rawTile, color256, k = 8)
            if (rle.size <= pal8Payload.size) {
                return buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PACKBITS, rle)
            }
            return buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PAL8, pal8Payload)
        }
        return buildTileRecord(tileIdx, ShutterbeamProtocol.CODEC_PAL4, pal4Payload)
    }

    private fun sharpenFrameInto(src: IntArray, width: Int, height: Int): IntArray {
        val total = width * height
        if (scratchSharpened.size < total) {
            scratchSharpened = IntArray(total)
        }
        val dst = scratchSharpened
        System.arraycopy(src, 0, dst, 0, total)
        if (width < 3 || height < 3) return dst

        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val idx = row + x
                val c = src[idx]
                val u = src[idx - width]
                val d = src[idx + width]
                val l = src[idx - 1]
                val r = src[idx + 1]

                val cR = (c ushr 16) and 0xFF
                val cG = (c ushr 8) and 0xFF
                val cB = c and 0xFF

                val dR = 4 * cR - ((u ushr 16) and 0xFF) - ((d ushr 16) and 0xFF) - ((l ushr 16) and 0xFF) - ((r ushr 16) and 0xFF)
                val dG = 4 * cG - ((u ushr 8) and 0xFF) - ((d ushr 8) and 0xFF) - ((l ushr 8) and 0xFF) - ((r ushr 8) and 0xFF)
                val dB = 4 * cB - (u and 0xFF) - (d and 0xFF) - (l and 0xFF) - (r and 0xFF)

                val outR = (cR + (dR shr 3)).coerceIn(0, 255)
                val outG = (cG + (dG shr 3)).coerceIn(0, 255)
                val outB = (cB + (dB shr 3)).coerceIn(0, 255)
                dst[idx] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
        }
        return dst
    }

    private fun encodePal8Exact(rawTile: ByteArray, palette: IntArray, count: Int): ByteArray {
        val packedLen = (rawTile.size * 3 + 7) / 8
        val out = ByteArray(8 + packedLen)
        for (i in 0 until 8) {
            out[i] = palette[if (i < count) i else 0].toByte()
        }
        var acc = 0
        var bits = 0
        var outIdx = 8
        for (b in rawTile) {
            val v = b.toInt() and 0xFF
            var idx = 0
            for (k in 0 until count) {
                if (palette[k] == v) {
                    idx = k
                    break
                }
            }
            acc = (acc shl 3) or idx
            bits += 3
            if (bits >= 8) {
                bits -= 8
                out[outIdx++] = ((acc ushr bits) and 0xFF).toByte()
                acc = acc and ((1 shl bits) - 1)
            }
        }
        if (bits > 0) {
            out[outIdx] = ((acc shl (8 - bits)) and 0xFF).toByte()
        }
        return out
    }

    private fun buildTileRecord(tileIdx: Int, codec: Int, payload: ByteArray): ByteArray {
        val rec = ByteArray(4 + payload.size)
        rec[0] = (tileIdx and 0xFF).toByte()
        rec[1] = (codec and 0xFF).toByte()
        rec[2] = (payload.size and 0xFF).toByte()
        rec[3] = ((payload.size ushr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, rec, 4, payload.size)
        return rec
    }

    private fun encodePal2(rawTile: ByteArray, c0: Int, c1: Int): ByteArray {
        val packedLen = (rawTile.size + 7) / 8
        val out = ByteArray(2 + packedLen)
        out[0] = c0.toByte()
        out[1] = c1.toByte()
        var bit = 7
        var acc = 0
        var outIdx = 2
        for (b in rawTile) {
            if ((b.toInt() and 0xFF) == c1) {
                acc = acc or (1 shl bit)
            }
            bit--
            if (bit < 0) {
                out[outIdx++] = acc.toByte()
                acc = 0
                bit = 7
            }
        }
        if (bit != 7) {
            out[outIdx] = acc.toByte()
        }
        return out
    }

    private fun encodePal4Exact(rawTile: ByteArray, palette: IntArray, count: Int): ByteArray {
        val packedLen = (rawTile.size + 3) / 4
        val out = ByteArray(4 + packedLen)
        for (i in 0 until 4) {
            out[i] = palette[if (i < count) i else 0].toByte()
        }
        var shift = 6
        var acc = 0
        var outIdx = 4
        for (b in rawTile) {
            val v = b.toInt() and 0xFF
            var idx = 0
            for (k in 0 until count) {
                if (palette[k] == v) {
                    idx = k
                    break
                }
            }
            acc = acc or (idx shl shift)
            shift -= 2
            if (shift < 0) {
                out[outIdx++] = acc.toByte()
                acc = 0
                shift = 6
            }
        }
        if (shift != 6) {
            out[outIdx] = acc.toByte()
        }
        return out
    }

    private class QuantizedPalResult(
        val payload: ByteArray,
        val avgErrSq: Int,
    ) {
        operator fun component1(): ByteArray = payload
        operator fun component2(): Int = avgErrSq
    }

    private fun encodePalNQuantized(
        rawTile: ByteArray,
        color256: Boolean,
        k: Int,
    ): QuantizedPalResult {
        val uniqCodes = scratchUniqCodes
        val uniqCounts = scratchUniqCounts
        val uniqR = scratchUniqR
        val uniqG = scratchUniqG
        val uniqB = scratchUniqB
        val codeToPalIdx = scratchCodeToPal
        var uniqLen = 0

        for (b in rawTile) {
            val code = b.toInt() and 0xFF
            var found = -1
            for (i in 0 until uniqLen) {
                if (uniqCodes[i] == code) {
                    found = i
                    break
                }
            }
            if (found >= 0) {
                uniqCounts[found]++
            } else {
                val rgb = if (color256) color256ToRgb(code) else gcolor8ToRgb(code)
                uniqCodes[uniqLen] = code
                uniqCounts[uniqLen] = 1
                uniqR[uniqLen] = (rgb ushr 16) and 0xFF
                uniqG[uniqLen] = (rgb ushr 8) and 0xFF
                uniqB[uniqLen] = rgb and 0xFF
                uniqLen++
            }
        }

        // Seed 0 = most frequent color in the tile
        var seed0 = 0
        for (i in 1 until uniqLen) {
            if (uniqCounts[i] > uniqCounts[seed0]) seed0 = i
        }

        val centers = IntArray(k) { seed0 }
        val minDist = IntArray(uniqLen) { i ->
            perceptualSq(uniqR[i], uniqG[i], uniqB[i], uniqR[seed0], uniqG[seed0], uniqB[seed0])
        }

        for (cIdx in 1 until k) {
            var bestIdx = 0
            var bestScore = -1L
            for (i in 0 until uniqLen) {
                val score = minDist[i].toLong() * uniqCounts[i].toLong()
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
            centers[cIdx] = bestIdx
            val cr = uniqR[bestIdx]
            val cg = uniqG[bestIdx]
            val cb = uniqB[bestIdx]
            for (i in 0 until uniqLen) {
                val d = perceptualSq(uniqR[i], uniqG[i], uniqB[i], cr, cg, cb)
                if (d < minDist[i]) minDist[i] = d
            }
        }

        // One Lloyd medoid refinement pass
        val sumR = IntArray(k)
        val sumG = IntArray(k)
        val sumB = IntArray(k)
        val sumW = IntArray(k)
        for (i in 0 until uniqLen) {
            val w = uniqCounts[i]
            var bestK = 0
            var bestD = Int.MAX_VALUE
            for (cIdx in 0 until k) {
                val c = centers[cIdx]
                val d = perceptualSq(uniqR[i], uniqG[i], uniqB[i], uniqR[c], uniqG[c], uniqB[c])
                if (d < bestD) {
                    bestD = d
                    bestK = cIdx
                }
            }
            sumR[bestK] += uniqR[i] * w
            sumG[bestK] += uniqG[i] * w
            sumB[bestK] += uniqB[i] * w
            sumW[bestK] += w
        }

        val paletteCodes = IntArray(k)
        val palR = IntArray(k)
        val palG = IntArray(k)
        val palB = IntArray(k)
        for (cIdx in 0 until k) {
            if (sumW[cIdx] > 0) {
                val mr = sumR[cIdx] / sumW[cIdx]
                val mg = sumG[cIdx] / sumW[cIdx]
                val mb = sumB[cIdx] / sumW[cIdx]
                var bestI = centers[cIdx]
                var bestD = Int.MAX_VALUE
                for (i in 0 until uniqLen) {
                    val d = perceptualSq(uniqR[i], uniqG[i], uniqB[i], mr, mg, mb)
                    if (d < bestD) {
                        bestD = d
                        bestI = i
                    }
                }
                paletteCodes[cIdx] = uniqCodes[bestI]
                palR[cIdx] = uniqR[bestI]
                palG[cIdx] = uniqG[bestI]
                palB[cIdx] = uniqB[bestI]
            } else {
                val c = centers[cIdx]
                paletteCodes[cIdx] = uniqCodes[c]
                palR[cIdx] = uniqR[c]
                palG[cIdx] = uniqG[c]
                palB[cIdx] = uniqB[c]
            }
        }

        var totalErrSq = 0L
        for (i in 0 until uniqLen) {
            var bestK = 0
            var bestD = Int.MAX_VALUE
            for (cIdx in 0 until k) {
                val d = perceptualSq(uniqR[i], uniqG[i], uniqB[i], palR[cIdx], palG[cIdx], palB[cIdx])
                if (d < bestD) {
                    bestD = d
                    bestK = cIdx
                }
            }
            codeToPalIdx[uniqCodes[i]] = bestK
            totalErrSq += (bestD / 10L) * uniqCounts[i].toLong()
        }
        val avgErrSq = (totalErrSq / rawTile.size.coerceAtLeast(1)).toInt()

        if (k == 8) {
            val packedLen = (rawTile.size * 3 + 7) / 8
            val out = ByteArray(8 + packedLen)
            for (cIdx in 0 until 8) {
                out[cIdx] = paletteCodes[cIdx].toByte()
            }
            var acc = 0
            var bits = 0
            var outIdx = 8
            for (b in rawTile) {
                val idx = codeToPalIdx[b.toInt() and 0xFF] and 0x07
                acc = (acc shl 3) or idx
                bits += 3
                if (bits >= 8) {
                    bits -= 8
                    out[outIdx++] = ((acc ushr bits) and 0xFF).toByte()
                    acc = acc and ((1 shl bits) - 1)
                }
            }
            if (bits > 0) {
                out[outIdx] = ((acc shl (8 - bits)) and 0xFF).toByte()
            }
            return QuantizedPalResult(out, avgErrSq)
        }

        val packedLen = (rawTile.size + 3) / 4
        val out = ByteArray(4 + packedLen)
        for (cIdx in 0 until 4) {
            out[cIdx] = paletteCodes[cIdx].toByte()
        }
        var shift = 6
        var acc = 0
        var outIdx = 4
        for (b in rawTile) {
            val idx = codeToPalIdx[b.toInt() and 0xFF] and 0x03
            acc = acc or (idx shl shift)
            shift -= 2
            if (shift < 0) {
                out[outIdx++] = acc.toByte()
                acc = 0
                shift = 6
            }
        }
        if (shift != 6) {
            out[outIdx] = acc.toByte()
        }
        return QuantizedPalResult(out, avgErrSq)
    }

    companion object {
        // Scaled 4x4 Bayer ordered dither offsets for 2-bit gray
        private val BAYER_4X4 = arrayOf(
            intArrayOf(-40, 0, -30, 10),
            intArrayOf(20, -20, 30, -10),
            intArrayOf(-25, 15, -35, 5),
            intArrayOf(35, -5, 25, -15),
        )

        // Gentler 4x4 Bayer matrix for hi-res 200x228 color (sharper edges, less grain)
        private val BAYER_4X4_CRISP = arrayOf(
            intArrayOf(-24, 0, -18, 6),
            intArrayOf(12, -12, 18, -6),
            intArrayOf(-15, 9, -21, 3),
            intArrayOf(21, -3, 15, -9),
        )

        // Subtle 2x2 threshold-smoothing dither for 256-color gradients without grain
        private val COLOR256_DITHER_2X2 = arrayOf(
            intArrayOf(-6, 6),
            intArrayOf(3, -3),
        )

        private val RB_LEVELS_6 = intArrayOf(0, 85, 128, 170, 213, 255)
        private val G_LEVELS_7 = intArrayOf(0, 43, 85, 128, 170, 213, 255)

        private val SHADOW_CODES = intArrayOf(252, 253, 254, 255)
        private val SHADOW_RGB = intArrayOf(
            (43 shl 16) or (43 shl 8) or 43,
            (43 shl 16) or (43 shl 8) or 0,
            (0 shl 16) or (0 shl 8) or 43,
            (43 shl 16) or (0 shl 8) or 0,
        )

        private fun perceptualSq(r1: Int, g1: Int, b1: Int, r2: Int, g2: Int, b2: Int): Int {
            val dr = r1 - r2
            val dg = g1 - g2
            val db = b1 - b2
            return 3 * dr * dr + 6 * dg * dg + db * db
        }

        /**
         * Subtle 1.12x contrast + 1.14x saturation boost so Pebble's reflective MIP screen
         * renders crisp, vivid camera imagery rather than washed-out tones.
         */
        fun enhancePixel(argb: Int): Int {
            val r0 = (argb ushr 16) and 0xFF
            val g0 = (argb ushr 8) and 0xFF
            val b0 = argb and 0xFF

            val rC = 128 + (((r0 - 128) * 1147) shr 10)
            val gC = 128 + (((g0 - 128) * 1147) shr 10)
            val bC = 128 + (((b0 - 128) * 1147) shr 10)

            val luma = (rC * 77 + gC * 150 + bC * 29) shr 8
            val rS = (luma + (((rC - luma) * 1167) shr 10)).coerceIn(0, 255)
            val gS = (luma + (((gC - luma) * 1167) shr 10)).coerceIn(0, 255)
            val bS = (luma + (((bC - luma) * 1167) shr 10)).coerceIn(0, 255)

            return (0xFF shl 24) or (rS shl 16) or (gS shl 8) or bS
        }

        fun color256ToRgb(code: Int): Int {
            val c = code and 0xFF
            if (c >= 252) {
                return SHADOW_RGB[c - 252]
            }
            val bIdx = c % 6
            val rem = c / 6
            val gIdx = rem % 7
            val rIdx = rem / 7
            val r = RB_LEVELS_6[rIdx.coerceIn(0, 5)]
            val g = G_LEVELS_7[gIdx.coerceIn(0, 6)]
            val b = RB_LEVELS_6[bIdx.coerceIn(0, 5)]
            return (r shl 16) or (g shl 8) or b
        }

        fun gcolor8ToRgb(code: Int): Int {
            val r = ((code ushr 4) and 0x03) * 85
            val g = ((code ushr 2) and 0x03) * 85
            val b = (code and 0x03) * 85
            return (r shl 16) or (g shl 8) or b
        }

        fun quantizeRgbToColor256(argb: Int, x: Int, y: Int): Byte {
            return quantizeRgbToColor256WithDither(argb, COLOR256_DITHER_2X2[y and 1][x and 1])
        }

        fun quantizeRgbToColor256(argb: Int): Byte {
            return quantizeRgbToColor256WithDither(argb, 0)
        }

        private fun quantizeRgbToColor256WithDither(argb: Int, dither: Int): Byte {
            val r = (((argb ushr 16) and 0xFF) + dither).coerceIn(0, 255)
            val g = (((argb ushr 8) and 0xFF) + dither).coerceIn(0, 255)
            val b = ((argb and 0xFF) + dither).coerceIn(0, 255)

            val rIdx = nearestIndex(r, RB_LEVELS_6)
            val gIdx = nearestIndex(g, G_LEVELS_7)
            val bIdx = nearestIndex(b, RB_LEVELS_6)
            val cubeCode = (rIdx * 7 + gIdx) * 6 + bIdx

            val maxCh = maxOf(r, maxOf(g, b))
            if (maxCh > 72) {
                return cubeCode.toByte()
            }

            var bestCode = cubeCode
            var bestDist = perceptualSq(
                r,
                g,
                b,
                RB_LEVELS_6[rIdx],
                G_LEVELS_7[gIdx],
                RB_LEVELS_6[bIdx],
            )
            for (s in SHADOW_CODES.indices) {
                val rgb = SHADOW_RGB[s]
                val d = perceptualSq(
                    r,
                    g,
                    b,
                    (rgb ushr 16) and 0xFF,
                    (rgb ushr 8) and 0xFF,
                    rgb and 0xFF,
                )
                if (d < bestDist) {
                    bestDist = d
                    bestCode = SHADOW_CODES[s]
                }
            }
            return bestCode.toByte()
        }

        private fun nearestIndex(v: Int, table: IntArray): Int {
            var bestIdx = 0
            var bestDist = abs(v - table[0])
            for (i in 1 until table.size) {
                val d = abs(v - table[i])
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }
            return bestIdx
        }

        fun quantizeRgbToGColor8(argb: Int, x: Int, y: Int): Byte {
            val d = BAYER_4X4_CRISP[y and 3][x and 3]
            val r = (((argb ushr 16) and 0xFF) + d).coerceIn(0, 255)
            val g = (((argb ushr 8) and 0xFF) + d).coerceIn(0, 255)
            val b = ((argb and 0xFF) + d).coerceIn(0, 255)

            val r2 = (r * 3 + 127) / 255
            val g2 = (g * 3 + 127) / 255
            val b2 = (b * 3 + 127) / 255
            return (0xC0 or (r2 shl 4) or (g2 shl 2) or b2).toByte()
        }

        fun quantizeRgbToGray2Bit(argb: Int, x: Int, y: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val luma = (r * 77 + g * 150 + b * 29) ushr 8
            val d = BAYER_4X4[y and 3][x and 3]
            val v = (luma + d).coerceIn(0, 255)
            return (v * 3 + 127) / 255
        }

        fun packBitsEncode(raw: ByteArray): ByteArray {
            if (raw.isEmpty()) return ByteArray(0)
            val out = ByteArrayOutputStream(raw.size)
            val literals = ByteArray(128)
            var litLen = 0
            var i = 0

            fun flushLiterals() {
                if (litLen > 0) {
                    out.write(litLen - 1)
                    out.write(literals, 0, litLen)
                    litLen = 0
                }
            }

            while (i < raw.size) {
                var run = 1
                while (i + run < raw.size && run < 128 && raw[i + run] == raw[i]) {
                    run++
                }
                if (run >= 3) {
                    flushLiterals()
                    out.write((257 - run) and 0xFF)
                    out.write(raw[i].toInt() and 0xFF)
                    i += run
                } else {
                    literals[litLen++] = raw[i]
                    i++
                    if (litLen == 128) {
                        flushLiterals()
                    }
                }
            }
            flushLiterals()
            return out.toByteArray()
        }

        fun packBitsDecode(encoded: ByteArray, expectedLen: Int): ByteArray {
            val out = ByteArray(expectedLen)
            var inPos = 0
            var outPos = 0
            while (inPos < encoded.size && outPos < expectedLen) {
                val hdr = encoded[inPos++].toInt()
                if (hdr >= 0) {
                    val count = hdr + 1
                    val toCopy = minOf(count, encoded.size - inPos, expectedLen - outPos)
                    System.arraycopy(encoded, inPos, out, outPos, toCopy)
                    inPos += count
                    outPos += toCopy
                } else if (hdr != -128) {
                    val count = 1 - hdr
                    if (inPos >= encoded.size) break
                    val value = encoded[inPos++]
                    val toFill = minOf(count, expectedLen - outPos)
                    for (k in 0 until toFill) {
                        out[outPos++] = value
                    }
                }
            }
            return out
        }

        fun pal2Decode(encoded: ByteArray, expectedLen: Int): ByteArray {
            val out = ByteArray(expectedLen)
            if (encoded.size < 2) return out
            val p0 = encoded[0]
            val p1 = encoded[1]
            var idx = 0
            var inPos = 2
            while (inPos < encoded.size && idx < expectedLen) {
                val b = encoded[inPos++].toInt() and 0xFF
                for (bit in 7 downTo 0) {
                    if (idx >= expectedLen) break
                    out[idx++] = if (((b ushr bit) and 1) != 0) p1 else p0
                }
            }
            return out
        }

        fun pal4Decode(encoded: ByteArray, expectedLen: Int): ByteArray {
            val out = ByteArray(expectedLen)
            if (encoded.size < 4) return out
            var idx = 0
            var inPos = 4
            while (inPos < encoded.size && idx < expectedLen) {
                val b = encoded[inPos++].toInt() and 0xFF
                for (shift in 6 downTo 0 step 2) {
                    if (idx >= expectedLen) break
                    out[idx++] = encoded[(b ushr shift) and 0x03]
                }
            }
            return out
        }

        fun pal8Decode(encoded: ByteArray, expectedLen: Int): ByteArray {
            val out = ByteArray(expectedLen)
            if (encoded.size < 8) return out
            var acc = 0
            var bits = 0
            var inPos = 8
            var idx = 0
            while (idx < expectedLen) {
                while (bits < 3 && inPos < encoded.size) {
                    acc = (acc shl 8) or (encoded[inPos++].toInt() and 0xFF)
                    bits += 8
                }
                if (bits < 3) break
                bits -= 3
                out[idx++] = encoded[(acc ushr bits) and 0x07]
                acc = acc and ((1 shl bits) - 1)
            }
            return out
        }

        fun pack6Encode(rawGColor8: ByteArray): ByteArray {
            val groups = (rawGColor8.size + 3) / 4
            val out = ByteArray(groups * 3)
            var i = 0
            var o = 0
            while (i < rawGColor8.size) {
                val p0 = rawGColor8[i].toInt() and 0x3F
                val p1 = if (i + 1 < rawGColor8.size) rawGColor8[i + 1].toInt() and 0x3F else 0
                val p2 = if (i + 2 < rawGColor8.size) rawGColor8[i + 2].toInt() and 0x3F else 0
                val p3 = if (i + 3 < rawGColor8.size) rawGColor8[i + 3].toInt() and 0x3F else 0
                out[o++] = ((p0 shl 2) or (p1 ushr 4)).toByte()
                out[o++] = (((p1 and 0x0F) shl 4) or (p2 ushr 2)).toByte()
                out[o++] = (((p2 and 0x03) shl 6) or p3).toByte()
                i += 4
            }
            return out
        }

        fun pack6Decode(encoded: ByteArray, expectedLen: Int): ByteArray {
            val out = ByteArray(expectedLen)
            var i = 0
            var o = 0
            while (i + 2 < encoded.size && o < expectedLen) {
                val b0 = encoded[i++].toInt() and 0xFF
                val b1 = encoded[i++].toInt() and 0xFF
                val b2 = encoded[i++].toInt() and 0xFF
                if (o < expectedLen) out[o++] = (0xC0 or (b0 ushr 2)).toByte()
                if (o < expectedLen) out[o++] = (0xC0 or ((b0 and 0x03) shl 4) or (b1 ushr 4)).toByte()
                if (o < expectedLen) out[o++] = (0xC0 or ((b1 and 0x0F) shl 2) or (b2 ushr 6)).toByte()
                if (o < expectedLen) out[o++] = (0xC0 or (b2 and 0x3F)).toByte()
            }
            return out
        }
    }
}
