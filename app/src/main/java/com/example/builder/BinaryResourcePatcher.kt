package com.example.builder

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal, spec-compliant binary Android resource patcher for:
 * 1. Binary AndroidManifest.xml (AXML): patches package name, versionName, and versionCode.
 * 2. resources.arsc: patches global string pool (app_name) and ResTable_package name.
 */
object BinaryResourcePatcher {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_XML_TYPE = 0x0003
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val FLAG_UTF8 = 0x00000100
    private const val ATTR_VERSION_CODE = 0x0101021b

    fun patchManifestXml(
        axml: ByteArray,
        replacements: Map<String, String>,
        newVersionCode: Int
    ): ByteArray {
        val buf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        val fileType = buf.getShort(0).toInt() and 0xFFFF
        require(fileType == RES_XML_TYPE) { "Invalid binary AndroidManifest.xml header: 0x${fileType.toString(16)}" }
        val fileHeaderSize = buf.getShort(2).toInt() and 0xFFFF

        val poolOffset = fileHeaderSize
        val patchedPool = patchStringPoolChunk(axml, poolOffset, replacements)
        val oldPoolSize = buf.getInt(poolOffset + 4)
        val restBytes = axml.copyOfRange(poolOffset + oldPoolSize, axml.size)

        // Patch versionCode integer inside <manifest> START_ELEMENT chunk in restBytes
        patchVersionCodeInXmlBody(restBytes, newVersionCode)

        val totalSize = fileHeaderSize + patchedPool.size + restBytes.size
        val out = ByteArrayOutputStream(totalSize)
        val header = axml.copyOfRange(0, fileHeaderSize)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(4, totalSize)
        out.write(header)
        out.write(patchedPool)
        out.write(restBytes)
        return out.toByteArray()
    }

    fun patchResourcesArsc(
        arsc: ByteArray,
        stringReplacements: Map<String, String>,
        newPackageName: String? = null
    ): ByteArray {
        val buf = ByteBuffer.wrap(arsc).order(ByteOrder.LITTLE_ENDIAN)
        val tableType = buf.getShort(0).toInt() and 0xFFFF
        require(tableType == RES_TABLE_TYPE) { "Invalid resources.arsc header: 0x${tableType.toString(16)}" }
        val tableHeaderSize = buf.getShort(2).toInt() and 0xFFFF

        val poolOffset = tableHeaderSize
        val oldPoolSize = buf.getInt(poolOffset + 4)
        val patchedPool = patchStringPoolChunk(arsc, poolOffset, stringReplacements)
        val restBytes = arsc.copyOfRange(poolOffset + oldPoolSize, arsc.size)

        // Optionally patch ResTable_package.name (128 UTF-16LE chars at offset 12 of package chunk)
        if (!newPackageName.isNullOrBlank()) {
            patchResTablePackageName(restBytes, newPackageName)
        }

        val totalSize = tableHeaderSize + patchedPool.size + restBytes.size
        val out = ByteArrayOutputStream(totalSize)
        val header = arsc.copyOfRange(0, tableHeaderSize)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(4, totalSize)
        out.write(header)
        out.write(patchedPool)
        out.write(restBytes)
        return out.toByteArray()
    }

    private fun patchResTablePackageName(body: ByteArray, newPkg: String) {
        var pos = 0
        val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        while (pos + 8 <= body.size) {
            val type = buf.getShort(pos).toInt() and 0xFFFF
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize <= 0 || pos + chunkSize > body.size) break
            if (type == RES_TABLE_PACKAGE_TYPE && chunkSize >= 12 + 256) {
                val nameOffset = pos + 12
                // Clear existing 256 bytes (128 UTF-16LE code units)
                for (i in 0 until 256) body[nameOffset + i] = 0
                val utf16 = newPkg.toByteArray(Charsets.UTF_16LE)
                val copyLen = minOf(utf16.size, 254)
                System.arraycopy(utf16, 0, body, nameOffset, copyLen)
                return
            }
            pos += chunkSize
        }
    }

    private fun patchVersionCodeInXmlBody(body: ByteArray, newVersionCode: Int) {
        val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        var versionCodeStringIndex = -1
        var pos = 0

        while (pos + 8 <= body.size) {
            val type = buf.getShort(pos).toInt() and 0xFFFF
            val headerSize = buf.getShort(pos + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize <= 0 || pos + chunkSize > body.size) break

            if (type == RES_XML_RESOURCE_MAP_TYPE) {
                val count = (chunkSize - headerSize) / 4
                for (i in 0 until count) {
                    val resId = buf.getInt(pos + headerSize + i * 4)
                    if (resId == ATTR_VERSION_CODE) {
                        versionCodeStringIndex = i
                        break
                    }
                }
            } else if (type == RES_XML_START_ELEMENT_TYPE && versionCodeStringIndex >= 0) {
                // Layout: [header 16B] [ns 4] [name 4] [attrStart 2] [attrSize 2] [attrCount 2] ...
                val attrStart = buf.getShort(pos + 24).toInt() and 0xFFFF
                val attrSize = buf.getShort(pos + 26).toInt() and 0xFFFF
                val attrCount = buf.getShort(pos + 28).toInt() and 0xFFFF
                val firstAttr = pos + 16 + attrStart
                for (i in 0 until attrCount) {
                    val aPos = firstAttr + i * attrSize
                    if (aPos + 20 > pos + chunkSize) break
                    val nameIdx = buf.getInt(aPos + 4)
                    if (nameIdx == versionCodeStringIndex) {
                        // TypedValue: size(2)=8, res0(1)=0, dataType(1)=0x10 (TYPE_INT_DEC), data(4)
                        buf.put(aPos + 15, 0x10.toByte())
                        buf.putInt(aPos + 16, newVersionCode.coerceAtLeast(1))
                        return
                    }
                }
            }
            pos += chunkSize
        }
    }

    private fun patchStringPoolChunk(
        data: ByteArray,
        offset: Int,
        replacements: Map<String, String>
    ): ByteArray {
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val type = buf.getShort(offset).toInt() and 0xFFFF
        require(type == RES_STRING_POOL_TYPE) { "Expected string pool chunk at $offset, got 0x${type.toString(16)}" }
        val headerSize = buf.getShort(offset + 2).toInt() and 0xFFFF
        val oldChunkSize = buf.getInt(offset + 4)
        val stringCount = buf.getInt(offset + 8)
        val styleCount = buf.getInt(offset + 12)
        val flags = buf.getInt(offset + 16)
        val stringsStart = buf.getInt(offset + 20)
        val stylesStart = buf.getInt(offset + 24)
        val isUtf8 = (flags and FLAG_UTF8) != 0

        val stringsBase = offset + stringsStart
        val decodedStrings = ArrayList<String>(stringCount)
        for (i in 0 until stringCount) {
            val strOff = stringsBase + buf.getInt(offset + headerSize + i * 4)
            val original = if (isUtf8) readUtf8String(data, strOff) else readUtf16String(data, strOff)
            decodedStrings.add(replacements[original] ?: original)
        }

        val newOffsets = IntArray(stringCount)
        val newStringsStream = ByteArrayOutputStream()
        for (i in 0 until stringCount) {
            newOffsets[i] = newStringsStream.size()
            if (isUtf8) {
                writeUtf8String(newStringsStream, decodedStrings[i])
            } else {
                writeUtf16String(newStringsStream, decodedStrings[i])
            }
        }
        // Pad strings block to 4-byte boundary
        while (newStringsStream.size() % 4 != 0) {
            newStringsStream.write(0)
        }
        val newStringsBytes = newStringsStream.toByteArray()

        val stylesBytes = if (styleCount > 0 && stylesStart > 0) {
            data.copyOfRange(offset + stylesStart, offset + oldChunkSize)
        } else {
            ByteArray(0)
        }

        val newStringsStart = headerSize + stringCount * 4 + styleCount * 4
        val newStylesStart = if (stylesBytes.isNotEmpty()) newStringsStart + newStringsBytes.size else 0
        val rawNewChunkSize = newStringsStart + newStringsBytes.size + stylesBytes.size
        val paddedChunkSize = (rawNewChunkSize + 3) and 3.inv()

        val out = ByteArray(paddedChunkSize)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        // Copy header and clear FLAG_SORTED (0x01) because string replacements can change sort order
        System.arraycopy(data, offset, out, 0, headerSize)
        outBuf.putInt(4, paddedChunkSize)
        outBuf.putInt(16, flags and 0x00000001.inv())
        outBuf.putInt(20, newStringsStart)
        outBuf.putInt(24, newStylesStart)

        // Write string offsets
        for (i in 0 until stringCount) {
            outBuf.putInt(headerSize + i * 4, newOffsets[i])
        }
        // Copy style offsets if any
        if (styleCount > 0) {
            System.arraycopy(
                data,
                offset + headerSize + stringCount * 4,
                out,
                headerSize + stringCount * 4,
                styleCount * 4
            )
        }
        System.arraycopy(newStringsBytes, 0, out, newStringsStart, newStringsBytes.size)
        if (stylesBytes.isNotEmpty()) {
            System.arraycopy(stylesBytes, 0, out, newStylesStart, stylesBytes.size)
        }
        return out
    }

    private fun readUtf8String(data: ByteArray, offset: Int): String {
        var pos = offset
        // Skip UTF-16 char length (1 or 2 bytes)
        if ((data[pos].toInt() and 0x80) != 0) pos += 2 else pos += 1
        // Read UTF-8 byte length (1 or 2 bytes)
        val byteLen = if ((data[pos].toInt() and 0x80) != 0) {
            val high = data[pos].toInt() and 0x7F
            val low = data[pos + 1].toInt() and 0xFF
            pos += 2
            (high shl 8) or low
        } else {
            val len = data[pos].toInt() and 0x7F
            pos += 1
            len
        }
        return String(data, pos, byteLen, Charsets.UTF_8)
    }

    private fun writeUtf8String(out: ByteArrayOutputStream, value: String) {
        val utf16Len = value.length
        val utf8Bytes = value.toByteArray(Charsets.UTF_8)
        writeUtf8Len(out, utf16Len)
        writeUtf8Len(out, utf8Bytes.size)
        out.write(utf8Bytes)
        out.write(0)
    }

    private fun writeUtf8Len(out: ByteArrayOutputStream, len: Int) {
        if (len >= 0x80) {
            out.write(((len shr 8) and 0x7F) or 0x80)
            out.write(len and 0xFF)
        } else {
            out.write(len and 0x7F)
        }
    }

    private fun readUtf16String(data: ByteArray, offset: Int): String {
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var pos = offset
        val first = buf.getShort(pos).toInt() and 0xFFFF
        val charLen = if ((first and 0x8000) != 0) {
            val second = buf.getShort(pos + 2).toInt() and 0xFFFF
            pos += 4
            ((first and 0x7FFF) shl 16) or second
        } else {
            pos += 2
            first
        }
        return String(data, pos, charLen * 2, Charsets.UTF_16LE)
    }

    private fun writeUtf16String(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_16LE)
        val charLen = value.length
        val lenBuf = ByteBuffer.allocate(if (charLen >= 0x8000) 4 else 2).order(ByteOrder.LITTLE_ENDIAN)
        if (charLen >= 0x8000) {
            lenBuf.putShort((((charLen shr 16) and 0x7FFF) or 0x8000).toShort())
            lenBuf.putShort((charLen and 0xFFFF).toShort())
        } else {
            lenBuf.putShort((charLen and 0xFFFF).toShort())
        }
        out.write(lenBuf.array())
        out.write(bytes)
        out.write(0)
        out.write(0)
    }
}
