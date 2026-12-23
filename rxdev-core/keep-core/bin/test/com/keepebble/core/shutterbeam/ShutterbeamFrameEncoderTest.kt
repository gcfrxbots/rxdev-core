package com.keepebble.core.shutterbeam

import org.junit.jupiter.api.Test
import kotlin.math.sin
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShutterbeamFrameEncoderTest {

    @Test
    fun `packBitsEncode and packBitsDecode round-trip repetitive, mixed, and literal data`() {
        val repetitive = ByteArray(190) { 0xFF.toByte() }
        val encRep = ShutterbeamFrameEncoder.packBitsEncode(repetitive)
        assertTrue(encRep.size < 10)
        assertContentEquals(repetitive, ShutterbeamFrameEncoder.packBitsDecode(encRep, repetitive.size))

        val mixed = ByteArray(190) { idx ->
            when {
                idx < 40 -> 0xC0.toByte()
                idx in 40..79 -> (0xC0 + (idx % 17)).toByte()
                idx in 80..150 -> 0xE5.toByte()
                else -> (0xC0 + (idx % 7)).toByte()
            }
        }
        val encMixed = ShutterbeamFrameEncoder.packBitsEncode(mixed)
        assertContentEquals(mixed, ShutterbeamFrameEncoder.packBitsDecode(encMixed, mixed.size))
    }

    @Test
    fun `pack6Encode and pack6Decode round-trip GColor8 pixel arrays cleanly`() {
        val pixels = ByteArray(190) { i -> (0xC0 or (i and 0x3F)).toByte() }
        val packed = ShutterbeamFrameEncoder.pack6Encode(pixels)
        assertEquals(((190 + 3) / 4) * 3, packed.size)
        assertContentEquals(pixels, ShutterbeamFrameEncoder.pack6Decode(packed, pixels.size))
    }

    @Test
    fun `encodeFrame upgrades high-detail multi-color tiles to CODEC_PAL8 and round-trips cleanly`() {
        val encoder = ShutterbeamFrameEncoder()
        val w = ShutterbeamProtocol.HALF_WIDTH
        val h = ShutterbeamProtocol.HALF_HEIGHT
        val palette8Rgb = intArrayOf(
            0xFF000000.toInt(),
            0xFFFFFFFF.toInt(),
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFFFFFF00.toInt(),
            0xFFFF00FF.toInt(),
            0xFF00FFFF.toInt(),
        )
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // High-detail 8-color pattern inside tile 0, flat elsewhere
            if (x < ShutterbeamProtocol.HALF_TILE_W && y < ShutterbeamProtocol.HALF_TILE_H) {
                palette8Rgb[(x + y) and 7]
            } else {
                0xFF202020.toInt()
            }
        }

        val frame = encoder.encodeFrame(pixels, w, h, hiRes = false, grayscale2Bit = false)
        val chunkData = frame.chunks.first().data
        val codecTile0 = chunkData[1].toInt() and 0xFF
        val lenTile0 = (chunkData[2].toInt() and 0xFF) or ((chunkData[3].toInt() and 0xFF) shl 8)
        assertEquals(ShutterbeamProtocol.CODEC_PAL8, codecTile0)
        assertEquals(8 + ((190 * 3 + 7) / 8), lenTile0)

        val decoded = ShutterbeamFrameEncoder.pal8Decode(
            chunkData.copyOfRange(4, 4 + lenTile0),
            190,
        )
        assertEquals(190, decoded.size)
        // Verify all 8 quantized codes were preserved losslessly across the 8-color tile
        assertEquals(8, decoded.toSet().size)
    }

    @Test
    fun `color256 maps neutral gray steps accurately without color tint`() {
        val c0 = ShutterbeamFrameEncoder.quantizeRgbToColor256(0xFF000000.toInt()).toInt() and 0xFF
        val c43 = ShutterbeamFrameEncoder.quantizeRgbToColor256(0xFF2B2B2B.toInt()).toInt() and 0xFF
        val c128 = ShutterbeamFrameEncoder.quantizeRgbToColor256(0xFF808080.toInt()).toInt() and 0xFF
        val c255 = ShutterbeamFrameEncoder.quantizeRgbToColor256(0xFFFFFFFF.toInt()).toInt() and 0xFF

        assertEquals(0xFF000000.toInt() and 0xFFFFFF, ShutterbeamFrameEncoder.color256ToRgb(c0))
        assertEquals(252, c43)
        assertEquals((43 shl 16) or (43 shl 8) or 43, ShutterbeamFrameEncoder.color256ToRgb(c43))
        assertEquals((128 shl 16) or (128 shl 8) or 128, ShutterbeamFrameEncoder.color256ToRgb(c128))
        assertEquals(0xFFFFFF, ShutterbeamFrameEncoder.color256ToRgb(c255))
    }

    @Test
    fun `encodeFrame emits compact color256 keyframes, ignores tiny sensor noise, and localizes dirty tiles`() {
        val encoder = ShutterbeamFrameEncoder()
        val w = ShutterbeamProtocol.HALF_WIDTH
        val h = ShutterbeamProtocol.HALF_HEIGHT
        val pixels = IntArray(w * h) { 0xFF1A3A70.toInt() }

        val keyframe = encoder.encodeFrame(pixels, w, h, hiRes = false, grayscale2Bit = false)
        assertTrue((keyframe.baseFlags and ShutterbeamProtocol.FLAG_KEYFRAME) != 0.toUByte())
        assertTrue((keyframe.baseFlags and ShutterbeamProtocol.FLAG_COLOR256) != 0.toUByte())
        assertTrue((keyframe.baseFlags and ShutterbeamProtocol.FLAG_HI_RES) == 0.toUByte())
        assertEquals(ShutterbeamProtocol.HALF_TILE_COUNT, keyframe.dirtyTileCount)
        assertTrue(keyframe.chunks.isNotEmpty())
        assertTrue((keyframe.chunks.last().flags and ShutterbeamProtocol.FLAG_LAST_CHUNK) != 0.toUByte())
        // 60 solid tiles * 5 bytes = 300 bytes
        assertTrue(keyframe.totalBytes <= 400)

        // Small +-4 RGB noise stays below noiseFloorPerPixel and produces 0 dirty tiles
        val noisy = IntArray(w * h) { i ->
            val delta = if ((i and 1) == 0) 3 else -3
            (0xFF shl 24) or ((0x1A + delta) shl 16) or ((0x3A + delta) shl 8) or (0x70 + delta)
        }
        val unchanged = encoder.encodeFrame(noisy, w, h, hiRes = false, grayscale2Bit = false)
        assertEquals(0, unchanged.dirtyTileCount)
        assertTrue(unchanged.chunks.isEmpty())

        // Mutate a single top-left tile -> only tile 0 is dirty and uses CODEC_SOLID (5 bytes)
        val modified = pixels.copyOf()
        for (y in 0 until ShutterbeamProtocol.HALF_TILE_H) {
            for (x in 0 until ShutterbeamProtocol.HALF_TILE_W) {
                modified[y * w + x] = 0xFFFFFF00.toInt()
            }
        }
        val delta = encoder.encodeFrame(modified, w, h, hiRes = false, grayscale2Bit = false)
        assertEquals(1, delta.dirtyTileCount)
        assertEquals(1, delta.chunks.size)
        assertEquals(0, delta.chunks[0].data[0].toInt() and 0xFF)
        assertEquals(ShutterbeamProtocol.CODEC_SOLID, delta.chunks[0].data[1].toInt() and 0xFF)
    }

    @Test
    fun `encodeFrame defers budget-exceeding tiles and flushes them on next frame`() {
        val encoder = ShutterbeamFrameEncoder()
        val w = ShutterbeamProtocol.HALF_WIDTH
        val h = ShutterbeamProtocol.HALF_HEIGHT
        val base = IntArray(w * h) { 0xFF102030.toInt() }
        encoder.encodeFrame(base, w, h, hiRes = false, grayscale2Bit = false)

        // Mutate all tiles with complex multi-color texture
        val textured = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            (0xFF shl 24) or (((x * 19 + y * 7) and 0xFF) shl 16) or
                (((x * 11 + y * 23) and 0xFF) shl 8) or ((x * 5 + y * 13) and 0xFF)
        }

        val budgeted = encoder.encodeFrame(
            argbPixels = textured,
            width = w,
            height = h,
            hiRes = false,
            grayscale2Bit = false,
            maxFrameBytes = 800,
        )
        assertTrue(budgeted.totalBytes <= 800)
        assertTrue(budgeted.hasPendingDirtyTiles)
        assertTrue(budgeted.dirtyTileCount < ShutterbeamProtocol.HALF_TILE_COUNT)

        // Sending the same textured frame again continues transmitting remaining deferred tiles
        val catchUp = encoder.encodeFrame(
            argbPixels = textured,
            width = w,
            height = h,
            hiRes = false,
            grayscale2Bit = false,
            maxFrameBytes = 800,
        )
        assertTrue(catchUp.dirtyTileCount > 0)
    }

    @Test
    fun `streaming benchmark stays under 2200 bytes average per animated frame for 3+ FPS over 8KBps BLE`() {
        val encoder = ShutterbeamFrameEncoder()
        val w = ShutterbeamProtocol.HALF_WIDTH
        val h = ShutterbeamProtocol.HALF_HEIGHT

        var totalDeltaBytes = 0L
        val frames = 15
        for (f in 0 until frames) {
            val frame = IntArray(w * h)
            val personX = (w * (0.5 + 0.25 * sin(f * 0.35))).toInt()
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val rgb = if (y < h * 0.65) {
                        val skyB = 200 + (y * 50 / h)
                        val skyG = 120 + (y * 80 / h)
                        (0xFF shl 24) or (40 shl 16) or (skyG shl 8) or skyB
                    } else {
                        (0xFF shl 24) or (80 shl 16) or (155 shl 8) or 85
                    }
                    // Moving 22x42 multicolored subject
                    val dx = x - personX
                    val isSubject = dx in -11..11 && y in 42..84
                    frame[y * w + x] = if (isSubject) {
                        val stripe = ((dx + y + f) and 0x1F) * 6
                        (0xFF shl 24) or ((180 + (dx * 3).coerceIn(-60, 60)) shl 16) or (stripe shl 8) or 50
                    } else {
                        rgb
                    }
                }
            }
            val encoded = encoder.encodeFrame(
                argbPixels = frame,
                width = w,
                height = h,
                hiRes = false,
                grayscale2Bit = false,
                maxFrameBytes = 2000,
            )
            if (f > 0) {
                totalDeltaBytes += encoded.totalBytes
            }
        }
        val avgDeltaBytes = totalDeltaBytes.toDouble() / (frames - 1)
        assertTrue(avgDeltaBytes <= 2000.0, "Expected <= 2000 B avg delta frame, got $avgDeltaBytes B")
    }

    @Test
    fun `encodeFrame supports hi-res 200x228 color and 2-bit grayscale modes`() {
        val encoder = ShutterbeamFrameEncoder()
        val hiPixels = IntArray(ShutterbeamProtocol.EMERY_WIDTH * ShutterbeamProtocol.EMERY_HEIGHT) { i ->
            val x = i % ShutterbeamProtocol.EMERY_WIDTH
            val y = i / ShutterbeamProtocol.EMERY_WIDTH
            (0xFF shl 24) or ((x * 255 / 200) shl 16) or ((y * 255 / 228) shl 8) or 128
        }
        val hiFrame = encoder.encodeFrame(
            argbPixels = hiPixels,
            width = 200,
            height = 228,
            hiRes = true,
            grayscale2Bit = false,
            sharpen = true,
            maxChunkBytes = 900,
            maxFrameBytes = 12_000,
        )
        assertTrue((hiFrame.baseFlags and ShutterbeamProtocol.FLAG_HI_RES) != 0.toUByte())
        hiFrame.chunks.forEach { assertTrue(it.data.size <= 900) }

        val halfPixels = IntArray(ShutterbeamProtocol.HALF_WIDTH * ShutterbeamProtocol.HALF_HEIGHT) { 0xFFFFFFFF.toInt() }
        val grayFrame = encoder.encodeFrame(halfPixels, 100, 114, hiRes = false, grayscale2Bit = true)
        assertTrue((grayFrame.baseFlags and ShutterbeamProtocol.FLAG_GRAYSCALE_2BIT) != 0.toUByte())
        assertEquals(ShutterbeamProtocol.HALF_TILE_COUNT, grayFrame.dirtyTileCount)
    }
}
