package com.keepebble.core.protocol

import com.keepebble.core.keep.KeepChecklist
import com.keepebble.core.keep.KeepColor
import com.keepebble.core.keep.KeepListItem
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PebbleProtocolTest {

    private data class UnpackedItem(
        val index: Int,
        val checked: Boolean,
        val hash: UInt,
        val text: String,
    )

    private data class UnpackedMeta(
        val index: Int,
        val hash: UInt,
        val colorId: Int,
        val uncheckedCount: Int,
        val title: String,
    )

    private fun readU32Le(buf: ByteArray, offset: Int): UInt =
        (buf[offset].toUInt() and 0xFFu) or
            ((buf[offset + 1].toUInt() and 0xFFu) shl 8) or
            ((buf[offset + 2].toUInt() and 0xFFu) shl 16) or
            ((buf[offset + 3].toUInt() and 0xFFu) shl 24)

    private fun unpackItemBatches(batches: List<ByteArray>): List<UnpackedItem> {
        val out = mutableListOf<UnpackedItem>()
        for (buf in batches) {
            var pos = 0
            while (pos + 7 <= buf.size) {
                val idx = buf[pos].toInt() and 0xFF
                val checked = buf[pos + 1].toInt() != 0
                val hash = readU32Le(buf, pos + 2)
                val textLen = buf[pos + 6].toInt() and 0xFF
                pos += 7
                assertTrue(pos + textLen <= buf.size, "Record extends past batch buffer")
                val text = buf.decodeToString(pos, pos + textLen)
                pos += textLen
                out.add(UnpackedItem(idx, checked, hash, text))
            }
            assertEquals(buf.size, pos)
        }
        return out
    }

    private fun unpackMetaBatches(batches: List<ByteArray>): List<UnpackedMeta> {
        val out = mutableListOf<UnpackedMeta>()
        for (buf in batches) {
            var pos = 0
            while (pos + 8 <= buf.size) {
                val idx = buf[pos].toInt() and 0xFF
                val hash = readU32Le(buf, pos + 1)
                val colorId = buf[pos + 5].toInt() and 0xFF
                val unchecked = buf[pos + 6].toInt() and 0xFF
                val titleLen = buf[pos + 7].toInt() and 0xFF
                pos += 8
                assertTrue(pos + titleLen <= buf.size, "Meta record extends past batch buffer")
                val title = buf.decodeToString(pos, pos + titleLen)
                pos += titleLen
                out.add(UnpackedMeta(idx, hash, colorId, unchecked, title))
            }
            assertEquals(buf.size, pos)
        }
        return out
    }

    @Test
    fun `encodeItemBatches packs single and multi-batch payloads with UTF-8 truncation`() {
        assertTrue(PebbleProtocol.encodeItemBatches(emptyList()).isEmpty())

        val longText = "Fresh organic heirloom sourdough baguette ".repeat(4)
        val items = listOf(
            KeepListItem("id-1", null, "list-1", "Milk", false, 300),
            KeepListItem("id-2", null, "list-1", "Café crème & Açai", true, 200),
            KeepListItem("id-3", null, "list-1", longText, false, 100),
            KeepListItem("id-4", null, "list-1", "Apples", false, 50),
        )

        val singleBatches = PebbleProtocol.encodeItemBatches(items)
        assertEquals(1, singleBatches.size)

        val splitBatches = PebbleProtocol.encodeItemBatches(items, maxBatchBytes = 90)
        assertTrue(splitBatches.size >= 2)
        splitBatches.forEach { batch ->
            assertTrue(batch.size <= 90)
        }

        val unpacked = unpackItemBatches(splitBatches)
        assertEquals(4, unpacked.size)
        assertEquals(0, unpacked[0].index)
        assertEquals(false, unpacked[0].checked)
        assertEquals(PebbleProtocol.fnv1a32("id-1"), unpacked[0].hash)
        assertEquals("Milk", unpacked[0].text)

        assertEquals(1, unpacked[1].index)
        assertEquals(true, unpacked[1].checked)
        assertEquals("Café crème & Açai", unpacked[1].text)

        assertEquals(2, unpacked[2].index)
        assertTrue(unpacked[2].text.toByteArray(Charsets.UTF_8).size <= PebbleProtocol.MAX_TEXT_BYTES)
        assertTrue(unpacked[2].text.endsWith("..."))

        assertEquals(3, unpacked[3].index)
        assertEquals("Apples", unpacked[3].text)
    }

    @Test
    fun `encodeListMetaBatches packs and splits metadata faithfully`() {
        assertTrue(PebbleProtocol.encodeListMetaBatches(emptyList()).isEmpty())

        val lists = listOf(
            KeepChecklist(
                id = "l1",
                title = "Shopping List",
                color = KeepColor.YELLOW,
                items = listOf(
                    KeepListItem("a", null, "l1", "Milk", false, 2),
                    KeepListItem("b", null, "l1", "Eggs", false, 1),
                    KeepListItem("c", null, "l1", "Bread", true, 0),
                ),
            ),
            KeepChecklist(
                id = "l2",
                title = "Hardware & Garden Supplies Long Name",
                color = KeepColor.GREEN,
                items = listOf(KeepListItem("d", null, "l2", "Nails", false, 1)),
            ),
            KeepChecklist(
                id = "l3",
                title = "",
                color = KeepColor.BLUE,
                items = emptyList(),
            ),
        )

        val splitBatches = PebbleProtocol.encodeListMetaBatches(lists, maxBatchBytes = 50)
        assertTrue(splitBatches.size >= 2)
        splitBatches.forEach { batch -> assertTrue(batch.size <= 50) }

        val unpacked = unpackMetaBatches(splitBatches)
        assertEquals(3, unpacked.size)

        assertEquals(0, unpacked[0].index)
        assertEquals(PebbleProtocol.fnv1a32("l1"), unpacked[0].hash)
        assertEquals(KeepColor.YELLOW.protocolId, unpacked[0].colorId)
        assertEquals(2, unpacked[0].uncheckedCount)
        assertEquals("Shopping List", unpacked[0].title)

        assertEquals(1, unpacked[1].index)
        assertEquals(KeepColor.GREEN.protocolId, unpacked[1].colorId)
        assertEquals(1, unpacked[1].uncheckedCount)
        assertTrue(unpacked[1].title.toByteArray(Charsets.UTF_8).size <= PebbleProtocol.MAX_TITLE_BYTES)

        assertEquals(2, unpacked[2].index)
        assertEquals(KeepColor.BLUE.protocolId, unpacked[2].colorId)
        assertEquals(0, unpacked[2].uncheckedCount)
        assertEquals("Untitled List", unpacked[2].title)
    }

    @Test
    fun `cache digests are deterministic and sensitive to changes`() {
        assertEquals(0u, PebbleProtocol.computeActiveListDigest(null, true))
        assertEquals(0u, PebbleProtocol.computeMetaDigest(emptyList()))

        val baseList = KeepChecklist(
            id = "l1",
            title = "Shopping",
            color = KeepColor.YELLOW,
            items = listOf(
                KeepListItem("i1", null, "l1", "Milk", false, 200),
                KeepListItem("i2", null, "l1", "Eggs", true, 100),
            ),
        )
        val digestBase = PebbleProtocol.computeActiveListDigest(baseList, showChecked = true)
        assertNotEquals(0u, digestBase)
        assertEquals(digestBase, PebbleProtocol.computeActiveListDigest(baseList.copy(), showChecked = true))

        val toggled = baseList.copy(
            items = listOf(
                baseList.items[0].copy(checked = true),
                baseList.items[1],
            ),
        )
        assertNotEquals(digestBase, PebbleProtocol.computeActiveListDigest(toggled, showChecked = true))

        val recolored = baseList.copy(color = KeepColor.GREEN)
        assertNotEquals(digestBase, PebbleProtocol.computeActiveListDigest(recolored, showChecked = true))

        val renamed = baseList.copy(title = "Groceries")
        assertNotEquals(digestBase, PebbleProtocol.computeActiveListDigest(renamed, showChecked = true))

        val editedText = baseList.copy(
            items = listOf(baseList.items[0].copy(text = "Oat Milk"), baseList.items[1]),
        )
        assertNotEquals(digestBase, PebbleProtocol.computeActiveListDigest(editedText, showChecked = true))

        val metaBase = PebbleProtocol.computeMetaDigest(listOf(baseList))
        assertNotEquals(0u, metaBase)
        assertEquals(metaBase, PebbleProtocol.computeMetaDigest(listOf(baseList.copy())))
        assertNotEquals(metaBase, PebbleProtocol.computeMetaDigest(listOf(recolored)))
        assertNotEquals(metaBase, PebbleProtocol.computeMetaDigest(listOf(renamed)))
        assertNotEquals(metaBase, PebbleProtocol.computeMetaDigest(listOf(toggled)))
    }
}
