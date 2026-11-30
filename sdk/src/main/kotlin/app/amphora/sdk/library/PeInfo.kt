package app.amphora.sdk.library

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Decoded icon extracted from a PE executable's `.rsrc` section. */
internal sealed interface PeIconData {
    /** Vista+ PNG-encoded icon payload. */
    data class Png(val bytes: ByteArray) : PeIconData {
        override fun equals(other: Any?): Boolean = other is Png && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    /** Decoded top-down ARGB_8888 pixel buffer. */
    data class Argb(val width: Int, val height: Int, val pixels: IntArray) : PeIconData {
        override fun equals(other: Any?): Boolean =
            other is Argb && width == other.width && height == other.height && pixels.contentEquals(other.pixels)

        override fun hashCode(): Int = (width * 31 + height) * 31 + pixels.contentHashCode()
    }

    /** Encodes this icon to standard PNG bytes (pure JVM, no Android Bitmap dependency). */
    fun toPngBytes(): ByteArray = when (this) {
        is Png -> bytes
        is Argb -> encodePng(width, height, pixels)
    }
}

/** Minimal PE header and `.rsrc` icon reader for Windows executables. */
internal object PeInfo {
    private const val PE_SIGNATURE = 0x00004550
    private const val MAGIC_PE32 = 0x010B
    private const val MAGIC_PE32_PLUS = 0x020B
    private const val RT_ICON = 3
    private const val RT_GROUP_ICON = 14
    private const val MAX_SECTIONS = 256
    private const val MAX_DIR_ENTRIES = 2048
    private const val MAX_ICON_BYTES = 4 * 1024 * 1024
    private const val MAX_GROUP_BYTES = 64 * 1024
    private const val MAX_ICON_DIM = 512
    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** The machine type, or null when [file] is not a PE executable. */
    fun arch(file: File): PeArch? = try {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 0x40) return null
            if (raf.readUnsignedByte() != 'M'.code || raf.readUnsignedByte() != 'Z'.code) return null
            raf.seek(0x3c)
            val peOffset = Integer.reverseBytes(raf.readInt()).toLong()
            if (peOffset <= 0 || peOffset > raf.length() - 24) return null
            raf.seek(peOffset)
            if (Integer.reverseBytes(raf.readInt()) != PE_SIGNATURE) return null
            when (java.lang.Short.reverseBytes(raf.readShort()).toInt() and 0xffff) {
                0x014c -> PeArch.X86
                0x8664 -> PeArch.X64
                0xaa64 -> PeArch.Arm64
                0xa641 -> PeArch.Arm64ec
                else -> PeArch.Unknown
            }
        }
    } catch (_: IOException) {
        null
    }

    /**
     * Extracts the best application icon from [file]'s PE `.rsrc` tree
     * (`RT_GROUP_ICON` -> `RT_ICON`). Never throws on malformed or truncated inputs.
     */
    fun extractBestIcon(file: File): PeIconData? = try {
        if (!file.isFile) return null
        RandomAccessFile(file, "r").use { raf -> parseBestIcon(raf) }
    } catch (_: Throwable) {
        null
    }

    private data class Section(val virtualAddress: Long, val virtualSize: Long, val rawSize: Long, val rawOffset: Long)

    private data class ResourceLeaf(val rva: Long, val size: Long)

    private data class GroupEntry(val width: Int, val height: Int, val bitCount: Int, val iconId: Int)

    private fun parseBestIcon(raf: RandomAccessFile): PeIconData? {
        val fileLen = raf.length()
        if (fileLen < 0x40) return null
        if (raf.readUnsignedByte() != 'M'.code || raf.readUnsignedByte() != 'Z'.code) return null
        raf.seek(0x3c)
        val peOffset = readU32(raf)
        if (peOffset <= 0L || peOffset > fileLen - 24L) return null
        raf.seek(peOffset)
        if (readU32(raf) != PE_SIGNATURE.toLong()) return null

        // COFF File Header (20 bytes after 4-byte signature)
        raf.seek(peOffset + 6L)
        val sectionCount = readU16(raf)
        if (sectionCount <= 0 || sectionCount > MAX_SECTIONS) return null
        raf.seek(peOffset + 20L)
        val optionalHeaderSize = readU16(raf)
        val optOffset = peOffset + 24L
        if (optionalHeaderSize < 120 || optOffset + optionalHeaderSize > fileLen) return null

        raf.seek(optOffset)
        val magic = readU16(raf)
        val dataDirOffsetRel = when (magic) {
            MAGIC_PE32 -> 96
            MAGIC_PE32_PLUS -> 112
            else -> return null
        }
        val numRvaOffsetRel = dataDirOffsetRel - 4
        if (optionalHeaderSize < dataDirOffsetRel + 3 * 8) return null
        raf.seek(optOffset + numRvaOffsetRel)
        val numRvaAndSizes = readU32(raf)
        if (numRvaAndSizes <= 2L) return null

        // IMAGE_DIRECTORY_ENTRY_RESOURCE is index 2
        raf.seek(optOffset + dataDirOffsetRel + 2L * 8L)
        val rsrcRva = readU32(raf)
        val rsrcSize = readU32(raf)
        if (rsrcRva == 0L || rsrcSize == 0L) return null

        val sectionsOffset = optOffset + optionalHeaderSize.toLong()
        if (sectionsOffset + sectionCount.toLong() * 40L > fileLen) return null
        val sections = ArrayList<Section>(sectionCount)
        for (i in 0 until sectionCount) {
            val base = sectionsOffset + i.toLong() * 40L
            raf.seek(base + 8L)
            val vSize = readU32(raf)
            val vAddr = readU32(raf)
            val rSize = readU32(raf)
            val rPtr = readU32(raf)
            sections.add(Section(vAddr, vSize, rSize, rPtr))
        }

        fun rvaToFileOffset(rva: Long, size: Long): Long? {
            if (rva < 0L || size < 0L) return null
            for (s in sections) {
                val span = maxOf(s.virtualSize, s.rawSize)
                if (span <= 0L) continue
                val rel = rva - s.virtualAddress
                if (rel in 0L until s.rawSize) {
                    val filePos = s.rawOffset + rel
                    if (filePos >= 0L && filePos + size <= fileLen) return filePos
                }
            }
            return null
        }

        val rsrcBase = rvaToFileOffset(rsrcRva, 16L) ?: return null
        val rootEntries = readResourceDir(raf, rsrcBase, 0L, fileLen) ?: return null

        var groupIconSubOffset: Long? = null
        var iconSubOffset: Long? = null
        for ((nameOrId, offsetToData) in rootEntries) {
            val isName = (nameOrId and 0x80000000L) != 0L
            val isSubdir = (offsetToData and 0x80000000L) != 0L
            if (isName || !isSubdir) continue
            val subOffset = offsetToData and 0x7FFFFFFFL
            when (nameOrId.toInt()) {
                RT_GROUP_ICON -> if (groupIconSubOffset == null) groupIconSubOffset = subOffset
                RT_ICON -> if (iconSubOffset == null) iconSubOffset = subOffset
            }
        }
        val iconsDir = iconSubOffset ?: return null

        val iconLeaves = LinkedHashMap<Int, ResourceLeaf>()
        val iconIdEntries = readResourceDir(raf, rsrcBase, iconsDir, fileLen) ?: return null
        for ((iconIdRaw, iconOff) in iconIdEntries) {
            if ((iconIdRaw and 0x80000000L) != 0L) continue
            val leaf = firstLeaf(raf, rsrcBase, iconOff, fileLen) ?: continue
            iconLeaves.putIfAbsent(iconIdRaw.toInt(), leaf)
        }
        if (iconLeaves.isEmpty()) return null

        val candidates = ArrayList<Pair<GroupEntry, ResourceLeaf>>()
        if (groupIconSubOffset != null) {
            val groupEntries = readResourceDir(raf, rsrcBase, groupIconSubOffset, fileLen).orEmpty()
            for ((_, groupOff) in groupEntries) {
                val leaf = firstLeaf(raf, rsrcBase, groupOff, fileLen) ?: continue
                if (leaf.size < 6L || leaf.size > MAX_GROUP_BYTES) continue
                val groupBytes = readResourceBytes(raf, leaf, ::rvaToFileOffset) ?: continue
                val parsed = parseGroupIconDir(groupBytes)
                for (entry in parsed) {
                    val iconLeaf = iconLeaves[entry.iconId] ?: continue
                    candidates.add(entry to iconLeaf)
                }
                if (candidates.isNotEmpty()) break
            }
        }

        // Fallback when RT_GROUP_ICON is missing or empty: probe RT_ICON leaves directly.
        if (candidates.isEmpty()) {
            for ((id, leaf) in iconLeaves) {
                candidates.add(GroupEntry(0, 0, 0, id) to leaf)
            }
        }

        data class DecodedCandidate(val icon: PeIconData, val dim: Int, val bpp: Int, val isPng: Boolean)

        val decoded = ArrayList<DecodedCandidate>()
        for ((entry, leaf) in candidates) {
            if (leaf.size <= 0L || leaf.size > MAX_ICON_BYTES) continue
            val bytes = readResourceBytes(raf, leaf, ::rvaToFileOffset) ?: continue
            val icon = decodeIconResource(bytes) ?: continue
            val (dim, bpp, isPng) = when (icon) {
                is PeIconData.Png -> {
                    val pngDim = pngDimensions(bytes)?.let { (w, h) -> maxOf(w, h) }
                        ?: maxOf(entry.width, entry.height)
                    Triple(pngDim, 32, true)
                }
                is PeIconData.Argb -> {
                    val dibBpp = if (bytes.size >= 16) readLeU16(bytes, 14) else entry.bitCount
                    Triple(maxOf(icon.width, icon.height), dibBpp.coerceAtLeast(entry.bitCount), false)
                }
            }
            decoded.add(DecodedCandidate(icon, dim, bpp, isPng))
        }

        return decoded
            .sortedWith(
                compareByDescending<DecodedCandidate> { it.dim >= 48 }
                    .thenByDescending { it.dim }
                    .thenByDescending { it.bpp }
                    .thenByDescending { it.isPng },
            )
            .firstOrNull()
            ?.icon
    }

    private fun readResourceDir(
        raf: RandomAccessFile,
        rsrcBase: Long,
        relOffset: Long,
        fileLen: Long,
    ): List<Pair<Long, Long>>? {
        val dirPos = rsrcBase + relOffset
        if (dirPos < rsrcBase || dirPos + 16L > fileLen) return null
        raf.seek(dirPos + 12L)
        val namedCount = readU16(raf)
        val idCount = readU16(raf)
        val total = namedCount + idCount
        if (total <= 0 || total > MAX_DIR_ENTRIES) return null
        val entriesEnd = dirPos + 16L + total.toLong() * 8L
        if (entriesEnd > fileLen) return null
        val result = ArrayList<Pair<Long, Long>>(total)
        for (i in 0 until total) {
            val nameOrId = readU32(raf)
            val offsetToData = readU32(raf)
            result.add(nameOrId to offsetToData)
        }
        return result
    }

    private fun firstLeaf(raf: RandomAccessFile, rsrcBase: Long, offsetToData: Long, fileLen: Long): ResourceLeaf? {
        val isSubdir = (offsetToData and 0x80000000L) != 0L
        val targetOffset = offsetToData and 0x7FFFFFFFL
        if (!isSubdir) return readLeaf(raf, rsrcBase, targetOffset, fileLen)
        val langEntries = readResourceDir(raf, rsrcBase, targetOffset, fileLen) ?: return null
        for ((_, leafOff) in langEntries) {
            if ((leafOff and 0x80000000L) != 0L) continue
            readLeaf(raf, rsrcBase, leafOff, fileLen)?.let { return it }
        }
        return null
    }

    private fun readLeaf(raf: RandomAccessFile, rsrcBase: Long, relOffset: Long, fileLen: Long): ResourceLeaf? {
        val pos = rsrcBase + relOffset
        if (pos < rsrcBase || pos + 16L > fileLen) return null
        raf.seek(pos)
        val dataRva = readU32(raf)
        val size = readU32(raf)
        if (dataRva == 0L || size <= 0L) return null
        return ResourceLeaf(dataRva, size)
    }

    private fun readResourceBytes(
        raf: RandomAccessFile,
        leaf: ResourceLeaf,
        rvaToFileOffset: (Long, Long) -> Long?,
    ): ByteArray? {
        val filePos = rvaToFileOffset(leaf.rva, leaf.size) ?: return null
        if (leaf.size <= 0L || leaf.size > MAX_ICON_BYTES) return null
        val bytes = ByteArray(leaf.size.toInt())
        raf.seek(filePos)
        raf.readFully(bytes)
        return bytes
    }

    private fun parseGroupIconDir(bytes: ByteArray): List<GroupEntry> {
        if (bytes.size < 6) return emptyList()
        val reserved = readLeU16(bytes, 0)
        val type = readLeU16(bytes, 2)
        val count = readLeU16(bytes, 4)
        if (reserved != 0 || type != 1 || count <= 0) return emptyList()
        val maxEntries = minOf(count, (bytes.size - 6) / 14)
        val result = ArrayList<GroupEntry>(maxEntries)
        for (i in 0 until maxEntries) {
            val off = 6 + i * 14
            val w = (bytes[off].toInt() and 0xFF).let { if (it == 0) 256 else it }
            val h = (bytes[off + 1].toInt() and 0xFF).let { if (it == 0) 256 else it }
            val bpp = readLeU16(bytes, off + 6)
            val iconId = readLeU16(bytes, off + 12)
            result.add(GroupEntry(w, h, bpp, iconId))
        }
        return result
    }

    internal fun decodeIconResource(bytes: ByteArray): PeIconData? {
        if (bytes.size >= 24 && isPng(bytes)) {
            val dims = pngDimensions(bytes) ?: return null
            if (dims.first !in 1..MAX_ICON_DIM || dims.second !in 1..MAX_ICON_DIM) return null
            return PeIconData.Png(bytes)
        }
        return decodeDib(bytes)
    }

    private fun isPng(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_MAGIC.size) return false
        for (i in PNG_MAGIC.indices) {
            if (bytes[i] != PNG_MAGIC[i]) return false
        }
        return true
    }

    private fun pngDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 24 || !isPng(bytes)) return null
        // Verify IHDR chunk type at offset 12..15
        if (bytes[12] != 'I'.code.toByte() || bytes[13] != 'H'.code.toByte() ||
            bytes[14] != 'D'.code.toByte() || bytes[15] != 'R'.code.toByte()
        ) {
            return null
        }
        val w = readBeI32(bytes, 16)
        val h = readBeI32(bytes, 20)
        if (w <= 0 || h <= 0) return null
        return w to h
    }

    private fun decodeDib(bytes: ByteArray): PeIconData.Argb? {
        if (bytes.size < 40) return null
        val headerSize = readLeI32(bytes, 0)
        if (headerSize < 40 || headerSize > bytes.size) return null
        val width = readLeI32(bytes, 4)
        val rawHeight = readLeI32(bytes, 8)
        val planes = readLeU16(bytes, 12)
        val bpp = readLeU16(bytes, 14)
        val compression = readLeI32(bytes, 16)
        val clrUsed = readLeI32(bytes, 32)

        if (planes != 1 || compression != 0) return null
        if (width !in 1..MAX_ICON_DIM) return null
        val bottomUp = rawHeight > 0
        val absHeight = if (rawHeight == Int.MIN_VALUE) return null else kotlin.math.abs(rawHeight)
        val height = absHeight / 2
        if (height !in 1..MAX_ICON_DIM) return null
        if (bpp != 32 && bpp != 24 && bpp != 8 && bpp != 4 && bpp != 1) return null

        val paletteCount = when {
            bpp > 8 -> 0
            clrUsed > 0 -> minOf(clrUsed, 1 shl bpp)
            else -> 1 shl bpp
        }
        val paletteBytes = paletteCount.toLong() * 4L
        val xorOffsetLong = headerSize.toLong() + paletteBytes
        val xorStrideLong = ((width.toLong() * bpp.toLong() + 31L) / 32L) * 4L
        val xorSizeLong = xorStrideLong * height.toLong()
        if (xorOffsetLong + xorSizeLong > bytes.size.toLong()) return null

        val xorOffset = xorOffsetLong.toInt()
        val xorStride = xorStrideLong.toInt()
        val andOffsetLong = xorOffsetLong + xorSizeLong
        val andStrideLong = ((width.toLong() + 31L) / 32L) * 4L
        val hasAndMask = andOffsetLong + andStrideLong * height.toLong() <= bytes.size.toLong()
        val andOffset = andOffsetLong.toInt()
        val andStride = andStrideLong.toInt()

        val palette = if (paletteCount > 0) {
            IntArray(paletteCount) { idx ->
                val p = headerSize + idx * 4
                val b = bytes[p].toInt() and 0xFF
                val g = bytes[p + 1].toInt() and 0xFF
                val r = bytes[p + 2].toInt() and 0xFF
                (r shl 16) or (g shl 8) or b
            }
        } else {
            IntArray(0)
        }

        fun andTransparent(srcY: Int, x: Int): Boolean {
            if (!hasAndMask) return false
            val byteVal = bytes[andOffset + srcY * andStride + (x ushr 3)].toInt() and 0xFF
            return ((byteVal ushr (7 - (x and 7))) and 1) != 0
        }

        val pixels = IntArray(width * height)
        var anyAlpha = false
        for (srcY in 0 until height) {
            val dstY = if (bottomUp) height - 1 - srcY else srcY
            val rowOff = xorOffset + srcY * xorStride
            val dstRow = dstY * width
            when (bpp) {
                32 -> {
                    for (x in 0 until width) {
                        val p = rowOff + x * 4
                        val b = bytes[p].toInt() and 0xFF
                        val g = bytes[p + 1].toInt() and 0xFF
                        val r = bytes[p + 2].toInt() and 0xFF
                        val a = bytes[p + 3].toInt() and 0xFF
                        if (a != 0) anyAlpha = true
                        pixels[dstRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                24 -> {
                    for (x in 0 until width) {
                        val p = rowOff + x * 3
                        val b = bytes[p].toInt() and 0xFF
                        val g = bytes[p + 1].toInt() and 0xFF
                        val r = bytes[p + 2].toInt() and 0xFF
                        val a = if (andTransparent(srcY, x)) 0 else 0xFF
                        pixels[dstRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                8 -> {
                    for (x in 0 until width) {
                        val idx = bytes[rowOff + x].toInt() and 0xFF
                        val rgb = if (idx < palette.size) palette[idx] else 0
                        val a = if (andTransparent(srcY, x)) 0 else 0xFF
                        pixels[dstRow + x] = (a shl 24) or rgb
                    }
                }
                4 -> {
                    for (x in 0 until width) {
                        val byteVal = bytes[rowOff + (x ushr 1)].toInt() and 0xFF
                        val idx = if ((x and 1) == 0) (byteVal ushr 4) else (byteVal and 0x0F)
                        val rgb = if (idx < palette.size) palette[idx] else 0
                        val a = if (andTransparent(srcY, x)) 0 else 0xFF
                        pixels[dstRow + x] = (a shl 24) or rgb
                    }
                }
                1 -> {
                    for (x in 0 until width) {
                        val byteVal = bytes[rowOff + (x ushr 3)].toInt() and 0xFF
                        val idx = (byteVal ushr (7 - (x and 7))) and 1
                        val rgb = if (idx < palette.size) palette[idx] else 0
                        val a = if (andTransparent(srcY, x)) 0 else 0xFF
                        pixels[dstRow + x] = (a shl 24) or rgb
                    }
                }
            }
        }

        // Legacy 32-bit DIB icons leave alpha at 0 and encode transparency in the AND mask.
        if (bpp == 32 && !anyAlpha) {
            for (srcY in 0 until height) {
                val dstY = if (bottomUp) height - 1 - srcY else srcY
                val dstRow = dstY * width
                for (x in 0 until width) {
                    val a = if (andTransparent(srcY, x)) 0 else 0xFF
                    pixels[dstRow + x] = (a shl 24) or (pixels[dstRow + x] and 0x00FFFFFF)
                }
            }
        }

        return PeIconData.Argb(width, height, pixels)
    }

    private fun readU16(raf: RandomAccessFile): Int = java.lang.Short.reverseBytes(raf.readShort()).toInt() and 0xFFFF

    private fun readU32(raf: RandomAccessFile): Long = Integer.reverseBytes(raf.readInt()).toLong() and 0xFFFFFFFFL

    private fun readLeU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readLeI32(b: ByteArray, off: Int): Int = (b[off].toInt() and 0xFF) or
        ((b[off + 1].toInt() and 0xFF) shl 8) or
        ((b[off + 2].toInt() and 0xFF) shl 16) or
        ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun readBeI32(b: ByteArray, off: Int): Int = ((b[off].toInt() and 0xFF) shl 24) or
        ((b[off + 1].toInt() and 0xFF) shl 16) or
        ((b[off + 2].toInt() and 0xFF) shl 8) or
        (b[off + 3].toInt() and 0xFF)
}

/** Pure-JVM 32-bit RGBA PNG encoder so icon writing works identically on Android and JVM tests. */
private fun encodePng(width: Int, height: Int, argbPixels: IntArray): ByteArray {
    val raw = ByteArray(height * (1 + width * 4))
    var dst = 0
    for (y in 0 until height) {
        raw[dst++] = 0 // filter type: None
        val row = y * width
        for (x in 0 until width) {
            val px = argbPixels[row + x]
            raw[dst++] = ((px ushr 16) and 0xFF).toByte()
            raw[dst++] = ((px ushr 8) and 0xFF).toByte()
            raw[dst++] = (px and 0xFF).toByte()
            raw[dst++] = ((px ushr 24) and 0xFF).toByte()
        }
    }

    val compressed = ByteArrayOutputStream()
    val deflater = Deflater()
    try {
        deflater.setInput(raw)
        deflater.finish()
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) compressed.write(buf, 0, n)
        }
    } finally {
        deflater.end()
    }

    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN).apply {
        putInt(width)
        putInt(height)
        put(8) // bit depth
        put(6) // color type: RGBA
        put(0) // compression
        put(0) // filter
        put(0) // interlace
    }.array()
    writePngChunk(out, "IHDR", ihdr)
    writePngChunk(out, "IDAT", compressed.toByteArray())
    writePngChunk(out, "IEND", ByteArray(0))
    return out.toByteArray()
}

private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
    val typeBytes = type.toByteArray(Charsets.US_ASCII)
    val crc = CRC32().apply {
        update(typeBytes)
        update(data)
    }.value
    val header = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array()
    val trailer = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(crc.toInt()).array()
    out.write(header)
    out.write(typeBytes)
    out.write(data)
    out.write(trailer)
}
