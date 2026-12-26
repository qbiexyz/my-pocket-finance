package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LedgerInsightsTest {
    @Test fun noComparisonWhenPriorWindowOnlyContainsTransfersOrLaterDates() {
        val today = java.time.LocalDate.parse("2026-10-14")
        val snapshot = LedgerSnapshot(transactions = listOf(
            tx("t", TransactionType.TRANSFER, 100, "2026-09-01", "cash", "bank"),
            tx("u", TransactionType.INCOME, 100, "2026-09-15", to = "cash")
        ))
        assertEquals(false, LedgerInsights.comparison(snapshot, "2026-10", today).previousAvailable)
        assertEquals(true, LedgerInsights.comparison(snapshot, "2026-10", today.plusDays(1)).previousAvailable)
    }

    private val accounts = listOf(
        Account("shanghai", "上海商業銀行", AccountKind.BANK, 10_000),
        Account("esun", "玉山銀行", AccountKind.BANK, 20_000),
        Account("post", "郵局", AccountKind.BANK, 3_000),
        Account("cash", "現金", AccountKind.CASH, 4_000),
        Account("card", "玉山Unicard", AccountKind.CREDIT, 1_000)
    )
    private val categories = listOf(Category("food", "生活", "吃"), Category("drink", "生活", "飲料"), Category("bus", "交通", "公車"))
    private fun tx(id: String, type: TransactionType, amount: Long, date: String = "2026-10-14", from: String? = null, to: String? = null, category: String? = null) =
        Transaction(id, date, type, id, amount, from, to, category, createdAt = "2026-10-14T00:00:00Z", updatedAt = "2026-10-14T00:00:00Z")
    private val snapshot = LedgerSnapshot(accounts = accounts, categories = categories, transactions = listOf(
        tx("薪資", TransactionType.INCOME, 100_000, "2026-10-01", to = "esun"),
        tx("午餐", TransactionType.EXPENSE, 12_000, from = "card", category = "food"),
        tx("奶茶", TransactionType.EXPENSE, 3_000, from = "cash", category = "drink"),
        tx("公車", TransactionType.EXPENSE, 1_000, from = "cash", category = "bus"),
        tx("提款", TransactionType.TRANSFER, 5_000, from = "esun", to = "cash"),
        tx("繳卡費", TransactionType.REPAYMENT, 10_000, from = "esun", to = "card"),
        tx("上月吃", TransactionType.EXPENSE, 8_000, "2026-09-13", from = "cash", category = "food")
    ))

    @Test fun `filters intersect month type categories account endpoints and search`() {
        val selected = LedgerInsights.filter(snapshot, TransactionFilter(
            month = "2026-10", type = TransactionType.EXPENSE, majorCategories = setOf("生活"),
            categoryIds = setOf("food", "drink"), accountIds = setOf("cash", "card"), query = "3,000"
        ))
        // Money is in cents: search the displayed amount rather than the integer minor value.
        assertEquals(emptyList(), selected)
        assertEquals(listOf("奶茶"), LedgerInsights.filter(snapshot, TransactionFilter(
            month = "2026-10", type = TransactionType.EXPENSE, majorCategories = setOf("生活"),
            categoryIds = setOf("food", "drink"), accountIds = setOf("cash", "card"), query = "30.00"
        )).map { it.id })
        assertEquals(setOf("午餐", "奶茶"), LedgerInsights.filter(snapshot, TransactionFilter(
            month = "2026-10", majorCategories = setOf("生活"), accountIds = setOf("cash", "card")
        )).map { it.id }.toSet())
        assertEquals(listOf("午餐"), LedgerInsights.filter(snapshot, TransactionFilter(query = "Unicard", type = TransactionType.EXPENSE)).map { it.id })
    }

    @Test fun `account matching includes either endpoint without double counting`() {
        val selected = LedgerInsights.filter(snapshot, TransactionFilter(accountIds = setOf("esun", "cash"), month = "2026-10"))
        assertEquals(5, selected.size)
        assertEquals(1, selected.count { it.id == "提款" })
        val totals = LedgerInsights.totals(selected)
        assertEquals(TransactionTotals(5, 100_000, 4_000, 5_000, 10_000, 96_000), totals)
        val card = LedgerInsights.filter(snapshot, TransactionFilter(accountIds = setOf("card")))
        assertEquals(setOf("午餐", "繳卡費"), card.map { it.id }.toSet())
    }

    @Test fun `result and daily totals use only filtered rows and separate repayments`() {
        val selected = LedgerInsights.filter(snapshot, TransactionFilter(month = "2026-10"))
        assertEquals(TransactionTotals(6, 100_000, 16_000, 5_000, 10_000, 84_000), LedgerInsights.totals(selected))
        val days = LedgerInsights.dailyGroups(selected)
        assertEquals(listOf("2026-10-14", "2026-10-01"), days.map { it.date })
        assertEquals(TransactionTotals(5, 0, 16_000, 5_000, 10_000, -16_000), days.first().totals)
        assertEquals(TransactionTotals(0, 0, 0, 0, 0, 0), LedgerInsights.totals(emptyList()))
    }

    @Test fun `six month chart includes empty months and excludes transfer repayment`() {
        val months = LedgerInsights.sixMonths(snapshot, "2026-10")
        assertEquals(listOf("2026-05", "2026-06", "2026-07", "2026-08", "2026-09", "2026-10"), months.map { it.month })
        assertEquals(MonthlyCashFlow("2026-05", 0, 0, 0), months.first())
        assertEquals(MonthlyCashFlow("2026-10", 100_000, 16_000, 84_000), months.last())
        assertEquals(listOf("0001-01"), LedgerInsights.sixMonths(snapshot, "0001-01").map { it.month })
    }

    @Test fun `current comparison excludes future entries and uses elapsed days in prior month`() {
        val source = snapshot.copy(transactions = snapshot.transactions + listOf(
            tx("未來吃", TransactionType.EXPENSE, 9_000, "2026-10-15", "cash", category = "food"),
            tx("上月稍晚", TransactionType.EXPENSE, 7_000, "2026-09-15", "cash", category = "food")
        ))
        val comparison = LedgerInsights.comparison(source, "2026-10", LocalDate.of(2026, 10, 14))
        assertTrue(comparison.partialMonth)
        assertEquals(14, comparison.elapsedDays)
        assertEquals(16_000L, comparison.current.expenseMinor)
        assertEquals(8_000L, comparison.previous.expenseMinor)
        assertEquals(8_000L, comparison.expenseChangeMinor)
        val whole = LedgerInsights.comparison(source, "2026-10", LocalDate.of(2026, 11, 1))
        assertFalse(whole.partialMonth)
        assertEquals(25_000L, whole.current.expenseMinor)
        assertEquals(15_000L, whole.previous.expenseMinor)
    }

    @Test fun `comparison safely caps February and handles earliest month`() {
        val source = snapshot.copy(transactions = listOf(
            tx("月底", TransactionType.EXPENSE, 7_000, "2026-02-28", "cash", category = "food")
        ))
        assertEquals(7_000L, LedgerInsights.comparison(source, "2026-03", LocalDate.of(2026, 3, 30)).previous.expenseMinor)
        assertFalse(LedgerInsights.comparison(source, "0001-01").previousAvailable)
    }

    @Test fun `asset summary preserves archived money and credit overpayment`() {
        val source = LedgerSnapshot(accounts = listOf(
            Account("cash", "現金", AccountKind.CASH, 5_000),
            Account("bank", "封存銀行", AccountKind.BANK, 15_000, archived = true),
            Account("card", "信用卡", AccountKind.CREDIT, -2_000, archived = true)
        ))
        assertEquals(AssetSummary(20_000, -2_000, 22_000), LedgerInsights.assets(source))
        assertEquals(source.accounts, source.copy().accounts)
    }

    @Test fun `preferred order and expense default do not change financial records`() {
        assertEquals(listOf("card", "cash", "shanghai", "esun", "post"), LedgerInsights.preferredAccounts(accounts).map { it.id })
        assertEquals("card", LedgerInsights.defaultExpenseAccount(accounts)?.id)
        val neutral = listOf(Account("other", "日常信用卡", AccountKind.CREDIT)) + accounts
        assertEquals("other", LedgerInsights.defaultExpenseAccount(neutral)?.id)
        assertEquals(listOf("other", "card"), LedgerInsights.preferredAccounts(neutral).take(2).map { it.id })
        assertEquals("cash", LedgerInsights.defaultExpenseAccount(accounts.map { if (it.id == "card") it.copy(archived = true) else it })?.id)
        assertEquals(null, LedgerInsights.defaultExpenseAccount(emptyList()))
        assertEquals("shanghai", accounts.first().id)
    }

    @Test fun `aggregates never wrap overflowing Long values`() {
        val transactions = listOf(tx("1", TransactionType.INCOME, Long.MAX_VALUE, to = "cash"), tx("2", TransactionType.INCOME, 1, to = "cash"))
        assertFailsWith<IllegalArgumentException> { LedgerInsights.totals(transactions) }
        val source = LedgerSnapshot(accounts = listOf(Account("a", "A", AccountKind.BANK, Long.MAX_VALUE), Account("b", "B", AccountKind.CASH, 1)))
        assertEquals(emptyList(), Ledger.validate(source))
        assertFailsWith<IllegalArgumentException> { LedgerInsights.assets(source) }
    }

    @Test fun `asset conversion preserves both signed Long boundaries and rejects negative overflow`() {
        listOf(Long.MIN_VALUE, Long.MAX_VALUE).forEach { amount ->
            val source = LedgerSnapshot(accounts = listOf(Account("a", "A", AccountKind.BANK, amount)))
            assertEquals(AssetSummary(amount, 0, amount), LedgerInsights.assets(source))
        }
        val underflow = LedgerSnapshot(accounts = listOf(
            Account("a", "A", AccountKind.BANK, Long.MIN_VALUE), Account("b", "B", AccountKind.CASH, -1)
        ))
        assertEquals(emptyList(), Ledger.validate(underflow))
        assertFailsWith<IllegalArgumentException> { LedgerInsights.assets(underflow) }
    }

    @Test fun `version one backup decodes defaults and upgrades without changing rows`() {
        val v1 = LedgerJson.format.decodeFromString<LedgerSnapshot>("""{"schemaVersion":1,"exportedAt":"2026-10-14T00:00:00Z","accounts":[],"categories":[],"transactions":[],"favorites":[]}""")
        assertEquals(listOf("吃", "飲料"), v1.quickNames)
        val actualV1 = snapshot.copy(schemaVersion = 1)
        assertEquals(emptyList(), SnapshotChecks.compare(actualV1, actualV1.currentFormat()))
        assertEquals(actualV1.transactions, actualV1.currentFormat().transactions)
        assertEquals(actualV1.accounts, actualV1.currentFormat().accounts)
        val customized = actualV1.currentFormat().copy(quickNames = listOf("飲料", "吃", "交通"))
        val roundTrip = LedgerJson.format.decodeFromString<LedgerSnapshot>(LedgerJson.format.encodeToString(customized))
        assertEquals(customized, roundTrip)
        assertFalse(SnapshotChecks.compare(customized, customized.copy(quickNames = customized.quickNames.reversed())).isEmpty())
        assertEquals(emptyList(), Ledger.validate(customized.copy(quickNames = emptyList())))
        assertFalse(Ledger.validate(customized.copy(quickNames = listOf("吃", "吃"))).isEmpty())
    }
}
