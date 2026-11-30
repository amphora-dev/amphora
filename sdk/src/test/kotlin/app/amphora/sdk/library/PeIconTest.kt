package app.amphora.sdk.library

import app.amphora.sdk.internal.AmphoraPaths
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PeIconTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `extracts PNG RT_ICON from PE32+ executable`() {
        val png = PeIconData.Argb(64, 64, IntArray(64 * 64) { 0xFF_F2784B.toInt() }).toPngBytes()
        val pe = buildPeWithIcons(
            pe32Plus = true,
            entries = listOf(SyntheticIcon(id = 1, width = 64, height = 64, bpp = 32, payload = png)),
        )
        val extracted = PeInfo.extractBestIcon(write(pe))
        assertTrue(extracted is PeIconData.Png)
        assertArrayEquals(png, (extracted as PeIconData.Png).bytes)
    }

    @Test
    fun `extracts 32-bit BGRA DIB RT_ICON with alpha from PE32 executable`() {
        // 4x4 32-bit DIB: top-left red opaque, bottom-right green half-alpha
        val dib = build32BitDib(
            width = 4,
            height = 4,
            topDownPixels = IntArray(16) { idx ->
                when (idx) {
                    0 -> 0xFF_E03020.toInt()
                    15 -> 0x80_20C040.toInt()
                    else -> 0xFF_102030.toInt()
                }
            },
        )
        val pe = buildPeWithIcons(
            pe32Plus = false,
            entries = listOf(SyntheticIcon(id = 7, width = 4, height = 4, bpp = 32, payload = dib)),
        )
        val extracted = PeInfo.extractBestIcon(write(pe)) as? PeIconData.Argb
        assertNotNull(extracted)
        assertEquals(4, extracted!!.width)
        assertEquals(4, extracted.height)
        assertEquals(0xFF_E03020.toInt(), extracted.pixels[0])
        assertEquals(0x80_20C040.toInt(), extracted.pixels[15])

        val encoded = extracted.toPngBytes()
        assertTrue(encoded.size > 32)
        assertEquals(0x89.toByte(), encoded[0])
        assertEquals('P'.code.toByte(), encoded[1])
        assertEquals('N'.code.toByte(), encoded[2])
        assertEquals('G'.code.toByte(), encoded[3])
    }

    @Test
    fun `decodes 24-bit and 4-bit DIB icons using AND mask transparency`() {
        // 2x2 24-bit DIB where top-left pixel is masked transparent (AND bit = 1)
        val dib24 = build24BitDib2x2(topLeftTransparent = true)
        val pe24 = buildPeWithIcons(
            pe32Plus = true,
            entries = listOf(SyntheticIcon(id = 1, width = 2, height = 2, bpp = 24, payload = dib24)),
        )
        val icon24 = PeInfo.extractBestIcon(write(pe24)) as? PeIconData.Argb
        assertNotNull(icon24)
        assertEquals(0, (icon24!!.pixels[0] ushr 24) and 0xFF)
        assertEquals(0xFF, (icon24.pixels[1] ushr 24) and 0xFF)
        assertEquals(0xFF_112233.toInt(), icon24.pixels[1])

        // 2x2 4-bit paletted DIB
        val dib4 = build4BitDib2x2()
        val pe4 = buildPeWithIcons(
            pe32Plus = false,
            entries = listOf(SyntheticIcon(id = 2, width = 2, height = 2, bpp = 4, payload = dib4)),
        )
        val icon4 = PeInfo.extractBestIcon(write(pe4)) as? PeIconData.Argb
        assertNotNull(icon4)
        assertEquals(0xFF_FF0000.toInt(), icon4!!.pixels[0])
        assertEquals(0xFF_00FF00.toInt(), icon4.pixels[1])
    }

    @Test
    fun `prefers largest icon at least 48px and highest bpp`() {
        val small16 = build32BitDib(16, 16, IntArray(16 * 16) { 0xFF_111111.toInt() })
        val medium48 = build32BitDib(48, 48, IntArray(48 * 48) { 0xFF_222222.toInt() })
        val large128Png = PeIconData.Argb(128, 128, IntArray(128 * 128) { 0xFF_333333.toInt() }).toPngBytes()
        val pe = buildPeWithIcons(
            pe32Plus = true,
            entries = listOf(
                SyntheticIcon(id = 1, width = 16, height = 16, bpp = 32, payload = small16),
                SyntheticIcon(id = 2, width = 48, height = 48, bpp = 32, payload = medium48),
                SyntheticIcon(id = 3, width = 128, height = 128, bpp = 32, payload = large128Png),
            ),
        )
        val extracted = PeInfo.extractBestIcon(write(pe))
        assertTrue("should choose 128px PNG over 16px and 48px", extracted is PeIconData.Png)
        assertArrayEquals(large128Png, (extracted as PeIconData.Png).bytes)
    }

    @Test
    fun `returns null for PE without resource directory`() {
        val buffer = ByteBuffer.allocate(0x200).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(0, 'M'.code.toByte()).put(1, 'Z'.code.toByte())
        buffer.putInt(0x3c, 0x80)
        buffer.put(0x80, 'P'.code.toByte()).put(0x81, 'E'.code.toByte())
        buffer.putShort(0x84, 0x8664.toShort())
        assertNull(PeInfo.extractBestIcon(write(buffer.array())))
    }

    @Test
    fun `handles truncated and fuzzed malformed PEs safely without throwing`() {
        val validPng = PeIconData.Argb(64, 64, IntArray(64 * 64) { 0xFF_ABCDEF.toInt() }).toPngBytes()
        val validPe = buildPeWithIcons(
            pe32Plus = true,
            entries = listOf(SyntheticIcon(id = 1, width = 64, height = 64, bpp = 32, payload = validPng)),
        )

        // Truncated at various points
        for (len in listOf(0, 1, 2, 0x3f, 0x80, 0x100, 0x200, validPe.size / 2, validPe.size - 16)) {
            val truncated = validPe.copyOf(minOf(len, validPe.size))
            PeInfo.extractBestIcon(write(truncated))
        }

        // Random corruption across the PE headers and resource tables
        val rng = Random(42)
        repeat(60) {
            val mutated = validPe.copyOf()
            repeat(8) {
                mutated[rng.nextInt(mutated.size)] = rng.nextInt(256).toByte()
            }
            PeInfo.extractBestIcon(write(mutated))
        }

        // Completely random blobs prefixed with MZ
        repeat(40) {
            val junk = ByteArray(rng.nextInt(64, 1024))
            rng.nextBytes(junk)
            junk[0] = 'M'.code.toByte()
            junk[1] = 'Z'.code.toByte()
            PeInfo.extractBestIcon(write(junk))
        }

        assertNull(PeInfo.extractBestIcon(File(temp.root, "does-not-exist.exe")))
    }

    @Test
    fun `GameLibrary extracts icon on add and deletes cached cover on remove`() = runTest {
        val paths = AmphoraPaths(temp.newFolder("files"), temp.newFolder("cache"), null)
        val library = GameLibrary(paths, EmptyCoroutineContext, backgroundScope) { _, _ -> }
        val png = PeIconData.Argb(48, 48, IntArray(48 * 48) { 0xFF_F2784B.toInt() }).toPngBytes()
        val exe = File(temp.newFolder("game"), "Hero.exe").apply {
            writeBytes(
                buildPeWithIcons(
                    pe32Plus = true,
                    entries = listOf(SyntheticIcon(id = 1, width = 48, height = 48, bpp = 32, payload = png)),
                ),
            )
        }

        val added = library.add(exe) as AddResult.Added
        val iconFile = library.iconFile(added.game)
        assertTrue("icon should be cached on add", iconFile.isFile)
        assertArrayEquals(png, iconFile.readBytes())
        assertEquals(iconFile, library.ensureIcon(added.game))

        assertNull(library.remove(added.game.id))
        assertFalse("cached icon should be deleted on remove", iconFile.exists())
    }

    private data class SyntheticIcon(
        val id: Int,
        val width: Int,
        val height: Int,
        val bpp: Int,
        val payload: ByteArray,
    )

    private fun build32BitDib(width: Int, height: Int, topDownPixels: IntArray): ByteArray {
        val header = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(40)
            putInt(width)
            putInt(height * 2) // bottom-up XOR + AND
            putShort(1)
            putShort(32)
            putInt(0) // BI_RGB
            putInt(0)
            putInt(0)
            putInt(0)
            putInt(0)
            putInt(0)
        }.array()
        val xor = ByteArray(width * height * 4)
        for (srcY in 0 until height) {
            val logicalY = height - 1 - srcY
            for (x in 0 until width) {
                val px = topDownPixels[logicalY * width + x]
                val off = (srcY * width + x) * 4
                xor[off] = (px and 0xFF).toByte()
                xor[off + 1] = ((px ushr 8) and 0xFF).toByte()
                xor[off + 2] = ((px ushr 16) and 0xFF).toByte()
                xor[off + 3] = ((px ushr 24) and 0xFF).toByte()
            }
        }
        val andStride = ((width + 31) / 32) * 4
        val andMask = ByteArray(andStride * height)
        return header + xor + andMask
    }

    private fun build24BitDib2x2(topLeftTransparent: Boolean): ByteArray {
        val header = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(40)
            putInt(2)
            putInt(4) // 2 * 2
            putShort(1)
            putShort(24)
            putInt(0)
        }.array()
        // Row stride for 2x24bpp = 6 bytes -> padded to 8 bytes
        val xor = ByteArray(16)
        // Bottom row (logical y=1): srcY=0 -> BGR
        xor[0] = 0x33
        xor[1] = 0x22
        xor[2] = 0x11
        xor[3] = 0x33
        xor[4] = 0x22
        xor[5] = 0x11
        // Top row (logical y=0): srcY=1 -> BGR
        xor[8] = 0x33
        xor[9] = 0x22
        xor[10] = 0x11
        xor[11] = 0x33
        xor[12] = 0x22
        xor[13] = 0x11
        // AND mask stride = 4 bytes per row
        val andMask = ByteArray(8)
        if (topLeftTransparent) {
            // logical y=0 is srcY=1, x=0 is MSB (bit 7)
            andMask[4] = 0x80.toByte()
        }
        return header + xor + andMask
    }

    private fun build4BitDib2x2(): ByteArray {
        val header = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(40)
            putInt(2)
            putInt(4)
            putShort(1)
            putShort(4)
            putInt(0)
            putInt(0)
            putInt(0)
            putInt(0)
            putInt(2) // biClrUsed = 2
        }.array()
        // Palette: index 0 = red (B=0, G=0, R=255), index 1 = green (B=0, G=255, R=0)
        val palette = byteArrayOf(0, 0, 0xFF.toByte(), 0, 0, 0xFF.toByte(), 0, 0)
        // XOR stride for 2x4bpp = 4 bytes per row
        val xor = ByteArray(8)
        // Top row (srcY=1): pixel 0 = idx 0, pixel 1 = idx 1 -> 0x01
        xor[4] = 0x01
        val andMask = ByteArray(8)
        return header + palette + xor + andMask
    }

    /** Builds a valid synthetic PE32 or PE32+ image containing `.rsrc` with `RT_GROUP_ICON` + `RT_ICON`. */
    private fun buildPeWithIcons(pe32Plus: Boolean, entries: List<SyntheticIcon>): ByteArray {
        val peOffset = 0x80
        val optSize = if (pe32Plus) 240 else 224
        val rsrcRva = 0x2000
        val rsrcRawOffset = 0x400

        // Build GRPICONDIR payload
        val grp = ByteBuffer.allocate(6 + entries.size * 14).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0) // reserved
            putShort(1) // type = icon
            putShort(entries.size.toShort())
            for (e in entries) {
                put((if (e.width >= 256) 0 else e.width).toByte())
                put((if (e.height >= 256) 0 else e.height).toByte())
                put(0) // color count
                put(0) // reserved
                putShort(1) // planes
                putShort(e.bpp.toShort())
                putInt(e.payload.size)
                putShort(e.id.toShort())
            }
        }.array()

        // Lay out .rsrc section cleanly:
        // Root dir (2 entries: RT_ICON=3, RT_GROUP_ICON=14)
        // Level 2 RT_ICON dir (entries.size entries)
        // Level 2 RT_GROUP_ICON dir (1 entry: id=1)
        // Level 3 lang dirs (entries.size + 1, each 1 entry: lang=1033)
        // Data entries (entries.size + 1, each 16 bytes)
        // Raw payloads (aligned to 4 bytes)
        val rootDirOff = 0
        val rootDirSize = 16 + 2 * 8
        val iconL2Off = rootDirOff + rootDirSize
        val iconL2Size = 16 + entries.size * 8
        val groupL2Off = iconL2Off + iconL2Size
        val groupL2Size = 16 + 1 * 8

        val langDirSize = 16 + 8
        val iconL3Offsets = IntArray(entries.size) { idx -> groupL2Off + groupL2Size + idx * langDirSize }
        val groupL3Off = groupL2Off + groupL2Size + entries.size * langDirSize

        val dataEntryBase = groupL3Off + langDirSize
        val iconDataEntryOffsets = IntArray(entries.size) { idx -> dataEntryBase + idx * 16 }
        val groupDataEntryOff = dataEntryBase + entries.size * 16

        var payloadCursor = groupDataEntryOff + 16
        val iconPayloadOffsets = IntArray(entries.size)
        for (i in entries.indices) {
            iconPayloadOffsets[i] = payloadCursor
            payloadCursor = (payloadCursor + entries[i].payload.size + 3) and 3.inv()
        }
        val groupPayloadOff = payloadCursor
        payloadCursor = (payloadCursor + grp.size + 3) and 3.inv()
        val rsrcSize = payloadCursor

        val rsrc = ByteBuffer.allocate(rsrcSize).order(ByteOrder.LITTLE_ENDIAN)
        fun writeDir(off: Int, idEntries: List<Pair<Int, Int>>) {
            rsrc.position(off)
            rsrc.putInt(0) // characteristics
            rsrc.putInt(0) // timestamp
            rsrc.putShort(0) // major
            rsrc.putShort(0) // minor
            rsrc.putShort(0) // named entries
            rsrc.putShort(idEntries.size.toShort())
            for ((id, target) in idEntries) {
                rsrc.putInt(id)
                rsrc.putInt(target)
            }
        }
        fun writeDataEntry(off: Int, rva: Int, size: Int) {
            rsrc.position(off)
            rsrc.putInt(rva)
            rsrc.putInt(size)
            rsrc.putInt(0)
            rsrc.putInt(0)
        }

        val subdirBit = 0x80000000.toInt()
        writeDir(rootDirOff, listOf(3 to (subdirBit or iconL2Off), 14 to (subdirBit or groupL2Off)))
        writeDir(iconL2Off, entries.mapIndexed { idx, e -> e.id to (subdirBit or iconL3Offsets[idx]) })
        writeDir(groupL2Off, listOf(1 to (subdirBit or groupL3Off)))
        for (i in entries.indices) {
            writeDir(iconL3Offsets[i], listOf(1033 to iconDataEntryOffsets[i]))
            writeDataEntry(iconDataEntryOffsets[i], rsrcRva + iconPayloadOffsets[i], entries[i].payload.size)
            rsrc.position(iconPayloadOffsets[i])
            rsrc.put(entries[i].payload)
        }
        writeDir(groupL3Off, listOf(1033 to groupDataEntryOff))
        writeDataEntry(groupDataEntryOff, rsrcRva + groupPayloadOff, grp.size)
        rsrc.position(groupPayloadOff)
        rsrc.put(grp)

        val headers = ByteBuffer.allocate(rsrcRawOffset).order(ByteOrder.LITTLE_ENDIAN)
        headers.put(0, 'M'.code.toByte()).put(1, 'Z'.code.toByte())
        headers.putInt(0x3c, peOffset)
        headers.position(peOffset)
        headers.put('P'.code.toByte()).put('E'.code.toByte()).put(0).put(0)
        headers.putShort((if (pe32Plus) 0x8664 else 0x014c).toShort()) // machine
        headers.putShort(1) // numberOfSections
        headers.putInt(0) // timestamp
        headers.putInt(0) // symtab
        headers.putInt(0) // symcount
        headers.putShort(optSize.toShort()) // sizeOfOptionalHeader
        headers.putShort(0x0002) // characteristics

        val optOff = peOffset + 24
        headers.putShort(optOff, (if (pe32Plus) 0x020B else 0x010B).toShort())
        val dataDirOff = optOff + if (pe32Plus) 112 else 96
        headers.putInt(dataDirOff - 4, 16) // numberOfRvaAndSizes
        // DataDirectory[2] = RESOURCE
        headers.putInt(dataDirOff + 2 * 8, rsrcRva)
        headers.putInt(dataDirOff + 2 * 8 + 4, rsrcSize)

        // Section header .rsrc
        val secOff = optOff + optSize
        headers.position(secOff)
        headers.put(".rsrc\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII))
        headers.putInt(rsrcSize) // virtualSize
        headers.putInt(rsrcRva) // virtualAddress
        headers.putInt(rsrcSize) // sizeOfRawData
        headers.putInt(rsrcRawOffset) // pointerToRawData

        val out = ByteArrayOutputStream(rsrcRawOffset + rsrcSize)
        out.write(headers.array())
        out.write(rsrc.array())
        return out.toByteArray()
    }

    private fun write(bytes: ByteArray): File = temp.newFile().apply { writeBytes(bytes) }
}
