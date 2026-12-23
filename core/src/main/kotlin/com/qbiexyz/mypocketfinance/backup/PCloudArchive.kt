package com.qbiexyz.mypocketfinance.backup

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import java.util.zip.ZipEntry

/**
 * getzip(fileids=<one file>) returns an outer archive. Its STORED entries may use data
 * descriptors, which ZipInputStream cannot read. Use the central directory to bound the
 * member without saving the plaintext to disk or interpreting a remote name as a path.
 */
internal fun unpackCloudFile(bytes: ByteArray, file: CloudFile, checkActive: () -> Unit): ByteArray {
    fun verify(condition: Boolean) { if (!condition) malformedCloudResponse() }
    verify(bytes.size >= 98)
    val zip = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun short(at: Int) = zip.getShort(at).toInt() and 65535
    val end = bytes.size - 22
    verify(zip.getInt(end) == 0x06054b50 && short(end + 20) == 0 && zip.getInt(end + 4) == 0)
    verify(short(end + 8) == 1 && short(end + 10) == 1)
    val directory = zip.getInt(end + 16)
    verify(directory in 30..(end - 46) && zip.getInt(end + 12) == end - directory)
    verify(zip.getInt(directory) == 0x02014b50 && zip.getInt(directory + 42) == 0)
    verify(zip.getInt(0) == 0x04034b50 && short(6) == short(directory + 8) && short(6) and 1 == 0)
    val method = short(8)
    verify(method == short(directory + 10) && method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED))
    val compressed = zip.getInt(directory + 20)
    val size = zip.getInt(directory + 24)
    verify(file.size == size.toLong() && size in 1..(32 * 1024 * 1024))
    val nameLength = short(directory + 28)
    val offset = 30 + nameLength + short(28)
    verify(nameLength == short(26) && offset < directory && compressed in 1..(directory - offset))
    verify(directory + 46 + nameLength + short(directory + 30) + short(directory + 32) == end)
    val name = file.name.toByteArray()
    verify(nameLength == name.size && name.indices.all { name[it] == bytes[30 + it] && name[it] == bytes[directory + 46 + it] })
    val descriptorLength = directory - offset - compressed
    verify(if (short(6) and 8 != 0) descriptorLength == 12 || descriptorLength == 16 else descriptorLength == 0)
    checkActive()
    val result = ByteArray(size)
    if (method == ZipEntry.STORED) {
        verify(compressed == size)
        bytes.copyInto(result, 0, offset, offset + size)
    } else {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes, offset, compressed + 1) // raw inflater may need one byte of padding
            var written = 0
            while (written < size) {
                checkActive()
                val count = inflater.inflate(result, written, minOf(64 * 1024, size - written))
                verify(count > 0)
                written += count
            }
            verify(inflater.inflate(ByteArray(1)) == 0 && inflater.finished() && inflater.bytesRead == compressed.toLong())
        } catch (_: DataFormatException) {
            malformedCloudResponse()
        } finally { inflater.end() }
    }
    verify(CRC32().apply { update(result) }.value.toInt() == zip.getInt(directory + 16))
    return result
}
