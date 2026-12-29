package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.*
import kotlin.test.*

class RestoreComparisonTest {
    private val tx = Transaction("one", "2026-12-20", TransactionType.EXPENSE, "私人明細", 1234500)
    private val sample = LedgerSnapshot(exportedAt = "2026-12-18T16:00:00Z", transactions = listOf(tx, tx.copy(id = "two")))

    @Test fun lastPostedDateExcludesScheduledTransactions() {
        val later = sample.copy(transactions = listOf(tx.copy(date = "2027-01-01")))
        val text = RestoreComparison.describe(sample, later, java.time.LocalDate.parse("2026-12-20"))
        assertContains(text, "2026-12-20 → 尚無")
        assertFalse("2027-01-01" in text)
    }

    @Test fun sameCountCanHideRemovedAndChangedRecords() {
        val revised = sample.copy(transactions = listOf(tx.copy(amountMinor = 100), tx.copy(id = "three")))
        val text = RestoreComparison.describe(sample, revised)
        assertContains(text, "2026-12-19 00:00")
        assertContains(text, "將移除 1 筆、變更 1 筆、新增 1 筆")
        assertFalse("私人" in text || "12345" in text)
    }

    @Test fun sameDayTradesInADifferentOrderAreNotEquivalent() {
        val buy = InvestmentEvent("a", "2026-12-18", InvestmentKind.BUY, "0050", "測試 ETF",
            shares = 1, priceMinor = 10000, bankAccountId = "bank")
        val second = buy.copy(id = "b", priceMinor = 20000)
        val sale = buy.copy(id = "c", kind = InvestmentKind.SELL)
        val first = LedgerSnapshot(accounts = listOf(Account("bank", "測試", AccountKind.BANK)),
            investments = listOf(buy, second, sale))
        val last = first.copy(investments = listOf(buy, sale, second))
        assertTrue(Ledger.validate(first).isEmpty() && Ledger.validate(last).isEmpty())
        assertContains(RestoreComparison.describe(first, last), "投資順序變更")
    }

    @Test fun ignoresOrderAndDoesNotUseExportTimeAsEvidenceOfFreshness() {
        val text = RestoreComparison.describe(sample, sample.copy(exportedAt = "unknown", transactions = sample.transactions.reversed()))
        assertContains(text, "無差異")
        assertFalse("建立於" in text)
    }
}
