package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.*

class LedgerZipTest {
    private val ledger = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 8000)),
        categories = listOf(Category("food", "生活", "午餐")),
        transactions = listOf(Transaction("expense", "2026-12-19", TransactionType.EXPENSE,
            "麵", 4000, fromAccountId = "cash", categoryId = "food", note = "合成測試備註🍜")),
        planning = PlanningData(budgets = listOf(MonthlyBudget("month", "2026-12", null, 20000))),
        quickNames = listOf("餐廳")
    )

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun rejects(bytes: ByteArray) {
        assertFailsWith<IllegalArgumentException> { LedgerZip.decode(bytes) }
    }

    @Test fun sameLedgerIsReadableByGenericZipToolsAndByTheApp() {
        val bytes = LedgerZip.encode(ledger)
        ZipInputStream(bytes.inputStream()).use { input ->
            assertEquals("ledger.json", input.nextEntry.name)
            val text = input.readBytes().toString(Charsets.UTF_8)
            assertEquals(LedgerJson.format.encodeToString(ledger), text)
            assertTrue(text.contains("合成測試備註🍜"))
            assertNull(input.nextEntry)
        }
        assertEquals(ledger, LedgerZip.decode(bytes))
    }

    @Test fun rejectsTruncationSubstitutionAndBadCrcEvenIfThePayloadRemainsReadable() {
        val bytes = LedgerZip.encode(ledger)
        val directory = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(bytes.size - 6)
        for (cut in listOf(0, 33, directory, bytes.size - 12, bytes.size - 1)) rejects(bytes.copyOf(cut))
        for (position in listOf(30, 70, directory - 12, directory + 16, directory + 46, bytes.lastIndex)) {
            rejects(bytes.copyOf().also { it[position] = (it[position].toInt() xor 1).toByte() })
        }
        rejects(bytes + 0)
    }

    @Test fun rejectsForeignEntriesAndInvalidLedgers() {
        val json = LedgerJson.format.encodeToString(ledger).toByteArray()
        rejects(zip("../ledger.json" to json))
        rejects(zip("ledger.json" to json, "keys.json" to json))
        rejects(zip("ledger.json" to byteArrayOf(0xff.toByte())))
        rejects(zip("ledger.json" to """{"accounts":""".toByteArray()))
        val invalid = ledger.copy(accounts = emptyList())
        assertFailsWith<IllegalArgumentException> { LedgerZip.encode(invalid) }
        rejects(zip("ledger.json" to LedgerJson.format.encodeToString(invalid).toByteArray()))
    }

    @Test fun missingFieldsCannotDefaultToAnEmptyOrFreshLedger() {
        fun rejectJson(json: String) = rejects(zip("ledger.json" to json.toByteArray()))
        rejectJson("""{"quickNames":[]}""")
        val fields = LedgerJson.format.encodeToJsonElement(LedgerSnapshot.serializer(), ledger)
            as kotlinx.serialization.json.JsonObject
        for (field in fields.keys) rejectJson(kotlinx.serialization.json.JsonObject(fields - field).toString())
        rejectJson(LedgerJson.format.encodeToString(ledger.copy(exportedAt = "unknown")))
    }

    @Test fun rejectsLargeInputsAndExpansionBeyondDeclaredSize() {
        rejects(ByteArray(LedgerZip.MAX_BYTES + 1))
        val bytes = zip("ledger.json" to ByteArray(BackupCrypto.MAX_PLAINTEXT_BYTES + 1) { 32 })
        rejects(bytes)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(buffer.getInt(bytes.size - 6) + 24, 200)
        rejects(bytes)
    }
}
