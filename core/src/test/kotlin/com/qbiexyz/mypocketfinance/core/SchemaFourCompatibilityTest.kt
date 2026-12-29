package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SchemaFourCompatibilityTest {
    private val legacyTransactionJson = """
        {
            "id": "legacy",
            "date": "2026-10-01",
            "type": "EXPENSE",
            "title": "午餐",
            "amountMinor": 200,
            "fromAccountId": "cash",
            "toAccountId": null,
            "categoryId": "food",
            "note": "舊資料",
            "currency": "TWD",
            "createdAt": "2026-10-01T01:00:00Z",
            "updatedAt": "2026-10-02T02:00:00Z",
            "source": {
                "a": "1",
                "z": "2"
            }
        }
    """.trimIndent()
    private val transaction = LedgerJson.format.decodeFromString<Transaction>(legacyTransactionJson)
    private val base = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000)),
        categories = listOf(Category("food", "生活", "餐飲"), Category("bus", "交通", "公車")),
        transactions = listOf(transaction)
    )
    private val split = transaction.copy(categoryId = null, splits = listOf(TransactionSplit("a", "food", 100, "午餐"), TransactionSplit("b", "bus", 100, "公車")))

    @Test fun `legacy transaction serialization and stored v3 reconciliation fingerprint remain unchanged`() {
        assertTrue(transaction.splits.isEmpty())
        assertEquals(legacyTransactionJson, LedgerJson.format.encodeToString(transaction))
        assertFalse(LedgerJson.format.encodeToString(transaction).contains("\"splits\""))
        // Fixed SHA-256 from the original v3 financial encoding, including UTF-8 byte lengths.
        val legacyFingerprint = "9525de763e280033911bd61fc2d23e15556ba5a1085a866f5509cc1be217390a"
        val record = Reconciliation("old-check", "cash", "2026-10-02T03:00:00Z", 99_800, 99_800, legacyFingerprint)
        val legacy = base.copy(schemaVersion = 3, planning = PlanningData(reconciliations = listOf(record)))
        val upgraded = legacy.currentFormat()
        assertEquals(legacyFingerprint, Planning.fingerprint(upgraded, "cash"))
        assertTrue(Planning.isCurrent(upgraded, record))
        assertEquals(legacy.transactions, upgraded.transactions)
        val edited = upgraded.copy(transactions = listOf(split))
        assertNotEquals(legacyFingerprint, Planning.fingerprint(edited, "cash"))
        assertFalse(Planning.isCurrent(edited, record))
    }

    @Test fun `all supported old schemas upgrade metadata only with empty new fields`() {
        listOf(1, 2, 3).forEach { version ->
            val raw = """{"schemaVersion":$version,"exportedAt":"2026-10-01T00:00:00Z","accounts":[{"id":"cash","name":"現金","kind":"CASH","openingMinor":100000}],"categories":[{"id":"food","major":"生活","minor":"餐飲"}],"transactions":[$legacyTransactionJson],"favorites":[]}"""
            val old = LedgerJson.format.decodeFromString<LedgerSnapshot>(raw)
            assertEquals(emptyList(), Ledger.validate(old))
            assertTrue(old.trash.isEmpty())
            assertTrue(old.transactions.single().splits.isEmpty())
            val upgraded = old.currentFormat()
            assertEquals(CURRENT_LEDGER_VERSION, upgraded.schemaVersion)
            assertEquals(old.copy(schemaVersion = CURRENT_LEDGER_VERSION), upgraded)
            assertEquals(emptyList(), SnapshotChecks.compare(old, upgraded))
        }
        assertEquals(11, LedgerSnapshot().schemaVersion)
    }

    @Test fun `old schema claims cannot hide split or trash data before upgrade`() {
        listOf(1, 2, 3).forEach { version ->
            val variants = listOf(
                base.copy(schemaVersion = version, transactions = listOf(split)),
                base.copy(schemaVersion = version, transactions = emptyList(), trash = listOf(DeletedTransaction(transaction, "2026-10-15T00:00:00Z")))
            )
            variants.forEach { snapshot ->
                assertTrue(Ledger.validate(snapshot).any { "舊版帳本" in it })
                assertFailsWith<IllegalArgumentException> { snapshot.currentFormat() }
            }
        }
        assertFailsWith<IllegalArgumentException> { base.copy(schemaVersion = CURRENT_LEDGER_VERSION + 1).currentFormat() }
    }

    @Test fun `encrypted schema4 roundtrip contains full split rows active and in trash`() {
        val snapshot = base.copy(transactions = listOf(split, split.copy(id = "deleted")))
        val deleted = Trash.delete(snapshot, "deleted", Instant.parse("2026-10-15T00:00:00Z"))
        val encoded = LedgerJson.format.encodeToString(deleted)
        assertTrue(encoded.contains("\"splits\""))
        val password = "synthetic-split-v4".toCharArray()
        val ciphertext = BackupCrypto.encrypt(encoded.toByteArray(Charsets.UTF_8), password)
        val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(BackupCrypto.decrypt(ciphertext, password).toString(Charsets.UTF_8))
        assertEquals(deleted, restored)
        assertEquals(emptyList(), SnapshotChecks.compare(deleted, restored))
        assertEquals(listOf(split), restored.transactions)
        assertEquals(split.copy(id = "deleted"), restored.trash.single().transaction)
        assertEquals(99_800L, Ledger.balances(restored).getValue("cash"))
        assertEquals(MonthSummary(0, 200, mapOf("food" to 100L, "bus" to 100L)), Ledger.monthSummary(restored, "2026-10"))
    }
}
