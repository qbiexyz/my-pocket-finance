package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.Ledger
import com.qbiexyz.mypocketfinance.core.LedgerJson
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlinx.serialization.json.jsonObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Explicit, unencrypted export only. Never unpack files to disk or include app credentials. */
object LedgerZip {
    const val FILE_NAME = "MyPocketFinance.zip"
    const val MAX_BYTES = BackupCrypto.MAX_PLAINTEXT_BYTES + 64 * 1024
    private const val ENTRY = "ledger.json"

    // LedgerSnapshot has defaults for migrations. A portable ZIP is always a complete export.
    private val required = setOf("schemaVersion", "exportedAt", "accounts", "categories", "transactions",
        "favorites", "quickNames", "planning", "trash", "investments", "closeHistory")

    fun encode(snapshot: LedgerSnapshot): ByteArray {
        Instant.parse(snapshot.exportedAt)
        require(Ledger.validate(snapshot).isEmpty()) { "帳本未通過驗證" }
        val json = LedgerJson.format.encodeToString(snapshot).toByteArray()
        try {
            require(json.size <= BackupCrypto.MAX_PLAINTEXT_BYTES) { "帳本超過 8 MiB 上限" }
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use {
                it.putNextEntry(ZipEntry(ENTRY))
                it.write(json)
                it.closeEntry()
            }
            require(bytes.size() <= MAX_BYTES)
            return bytes.toByteArray()
        } finally { json.fill(0) }
    }

    fun decode(bytes: ByteArray): LedgerSnapshot = try {
        val directory = directory(bytes)
        val json = ByteArray(directory.size)
        try {
            ZipInputStream(bytes.inputStream()).use { source ->
                val entry = requireNotNull(source.nextEntry)
                require(entry.name == ENTRY && !entry.isDirectory)
                var offset = 0
                while (offset < json.size) {
                    val count = source.read(json, offset, json.size - offset)
                    require(count > 0)
                    offset += count
                }
                // Read the end of the member to enforce its CRC and detect expansion beyond the advertised size.
                require(source.read() == -1)
                require(entry.size == json.size.toLong() && entry.compressedSize == directory.compressed.toLong())
                require(entry.crc == directory.crc && source.nextEntry == null)
            }
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(json)).toString()
            val document = LedgerJson.format.parseToJsonElement(text).jsonObject
            require(document.keys.containsAll(required))
            LedgerJson.format.decodeFromJsonElement(LedgerSnapshot.serializer(), document).also {
                Instant.parse(it.exportedAt)
                require(Ledger.validate(it).isEmpty())
            }
        } finally { json.fill(0) }
    } catch (_: Exception) {
        throw IllegalArgumentException("ZIP 備份不完整、格式不符或帳本未通過驗證")
    }

    private data class Directory(val size: Int, val compressed: Int, val crc: Long)

    // ZipInputStream alone succeeds even if a copy was interrupted before the central directory.
    // Our format is a single non-ZIP64 member with no archive comment, split disks or trailing bytes.
    private fun directory(bytes: ByteArray): Directory {
        require(bytes.size in 98..MAX_BYTES)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(offset: Int) = buffer.getShort(offset).toInt() and 0xffff
        val end = bytes.size - 22
        require(buffer.getInt(end) == 0x06054b50 && buffer.getInt(end + 4) == 0)
        require(u16(end + 8) == 1 && u16(end + 10) == 1 && u16(end + 20) == 0)
        val central = buffer.getInt(end + 16)
        require(central in 30..(end - 46) && buffer.getInt(end + 12) == end - central)
        require(buffer.getInt(central) == 0x02014b50 && buffer.getInt(0) == 0x04034b50)
        require(u16(central + 34) == 0 && buffer.getInt(central + 42) == 0)
        val nameSize = u16(central + 28)
        require(nameSize == ENTRY.length && u16(26) == nameSize)
        require(end - central == 46 + nameSize + u16(central + 30) + u16(central + 32))
        require(String(bytes, central + 46, nameSize, Charsets.US_ASCII) == ENTRY)
        val flags = u16(6)
        require(flags == u16(central + 8) && flags and 1 == 0 && u16(8) == u16(central + 10))
        val compressed = buffer.getInt(central + 20)
        val size = buffer.getInt(central + 24)
        require(size in 1..BackupCrypto.MAX_PLAINTEXT_BYTES && compressed in 1..MAX_BYTES)
        val descriptorSize = central - (30 + nameSize + u16(28) + compressed)
        require(if (flags and 8 == 0) descriptorSize == 0 else descriptorSize == 12 || descriptorSize == 16)
        return Directory(size, compressed, buffer.getInt(central + 16).toLong() and 0xffffffffL)
    }
}
