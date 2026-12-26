package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.*

class AiLedgerTest {
    private val snapshot = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("bank", "銀行", AccountKind.BANK, 500_000), Account("card", "玉山信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("split-private-id", "2026-01-31", TransactionType.EXPENSE, "PRIVATE_TITLE", 30_000, "card", note = "PRIVATE_NOTE", source = mapOf("secret" to "PRIVATE_SOURCE"), splits = listOf(TransactionSplit("a", "meal", 20_000, "PRIVATE_PART_TITLE"), TransactionSplit("b", "ride", 10_000))),
            Transaction("income-private-id", "2026-02-02", TransactionType.INCOME, "PRIVATE_SALARY", 100_000, toAccountId = "bank"),
            Transaction("drink-private-id", "2026-02-03", TransactionType.EXPENSE, "PRIVATE_DRINK", 5_000, "cash", categoryId = "drink"),
            Transaction("refund-private-id", "2026-02-04", TransactionType.REFUND, "PRIVATE_REFUND", 2_000, toAccountId = "cash", splits = listOf(TransactionSplit("a", "meal", 2_000)), refundedTransactionId = "split-private-id"),
            Transaction("transfer-private-id", "2026-02-05", TransactionType.TRANSFER, "PRIVATE_TRANSFER", 3_000, "bank", "cash"),
            Transaction("repay-private-id", "2026-02-06", TransactionType.REPAYMENT, "PRIVATE_REPAY", 10_000, "bank", "card")
        ),
        trash = listOf(DeletedTransaction(Transaction("trash-private-id", "2026-02-05", TransactionType.EXPENSE, "PRIVATE_TRASH", 123, "cash", categoryId = "meal"), "2026-02-06T00:00:00Z"))
    )
    private val period = MonthRange(YearMonth.of(2026, 1), YearMonth.of(2026, 2))
    private fun query(type: String = "ALL", accounts: List<String> = emptyList(), categories: List<String> = emptyList()) = AiQuery("2026-01-01", "2026-02-28", type, accounts, categories)
    private fun JsonObject.amount(name: String) = getValue(name).jsonPrimitive.content

    @Test fun categoryQueryCountsSplitOnceAndUsesTheRefundDateAndActualReceivingAccount() {
        val meal = AiLedger.query(snapshot, query("EXPENSE", categories = listOf("meal")))
        assertEquals(setOf("split-private-id", "refund-private-id"), meal.transactions.map { it.id }.toSet())
        assertEquals(2, meal.totals.count)
        assertEquals(20_000L, meal.totals.grossExpenseMinor)
        assertEquals(2_000L, meal.totals.refundMinor)
        assertEquals(18_000L, meal.totals.expenseMinor)
        val card = AiLedger.query(snapshot, query("EXPENSE", accounts = listOf("card")))
        assertEquals(30_000L, card.totals.expenseMinor)
        val february = AiLedger.query(snapshot, query("EXPENSE", categories = listOf("meal")).copy(startDate = "2026-02-01"))
        assertEquals(-2_000L, february.totals.expenseMinor)
        assertEquals(listOf("refund-private-id"), february.transactions.map { it.id })
    }

    @Test fun fullTransactionBoundsPreserveExactCentsAndSplitCategoryTotals() {
        val base = query("EXPENSE", categories = listOf("meal"))
        fun lookup(mode: AmountMode, value: String, end: String = "") =
            AiLedger.query(snapshot, base.copy(amountMode = mode, amountValue = value, amountEnd = end))
        assertEquals(20_000L, lookup(AmountMode.EQ, "300").totals.expenseMinor)
        assertEquals(0, lookup(AmountMode.GT, "300").totals.count)
        assertEquals(1, lookup(AmountMode.GT, "299.99").totals.count)
        assertEquals(1, lookup(AmountMode.GTE, "300").totals.count)
        assertEquals(0, lookup(AmountMode.LT, "20").totals.count)
        assertEquals(1, lookup(AmountMode.LTE, "20").totals.count)
        assertEquals(2, lookup(AmountMode.BETWEEN, "20", "300").totals.count)
        assertFailsWith<IllegalArgumentException> { lookup(AmountMode.ANY, "10") }
        assertFailsWith<IllegalArgumentException> { lookup(AmountMode.BETWEEN, "10", "9.99") }
        assertFailsWith<IllegalArgumentException> { lookup(AmountMode.EQ, "1.001") }
        assertFailsWith<IllegalArgumentException> { lookup(AmountMode.GT, "92233720368547758.08") }
    }

    @Test fun transferMatchingBothAccountsIsCountedOnceAndNeverCountsAsIncomeOrExpense() {
        val result = AiLedger.query(snapshot, query("TRANSFER", accounts = listOf("cash", "bank")))
        assertEquals(1, result.totals.count)
        assertEquals(3_000L, result.totals.transferMinor)
        assertEquals(0L, result.totals.incomeMinor)
        assertEquals(0L, result.totals.expenseMinor)
        assertEquals(10_000L, AiLedger.query(snapshot, query("REPAYMENT")).totals.repaymentMinor)
    }

    @Test fun arbitraryDayBoundsAreInclusiveAndTrashIsNotReturned() {
        val result = AiLedger.query(snapshot, query().copy(startDate = "2026-02-03", endDate = "2026-02-05"))
        assertEquals(listOf("transfer-private-id", "refund-private-id", "drink-private-id"), result.transactions.map { it.id })
        assertEquals(3, result.totals.count)
        assertEquals(3_000L, result.totals.expenseMinor)
    }

    @Test fun invalidAndAmbiguousModelQueriesNeverSilentlyBecomeAnUnfilteredQuery() {
        val invalid = listOf(
            query().copy(startDate = "2026-02-30"), query().copy(startDate = "2026-2-01"),
            query().copy(startDate = "0000-01-01"), query().copy(startDate = "2026-03-01"),
            query().copy(startDate = "1926-01-01"), query().copy(type = "DELETE"),
            query().copy(accountIds = listOf("missing")), query().copy(categoryIds = listOf("missing")),
            query().copy(accountIds = listOf("bank", "bank")), query().copy(categoryIds = listOf("meal")),
            query("INCOME", categories = listOf("meal")), query().copy(needsClarification = "請問是哪一個帳戶？")
        )
        invalid.forEach { assertFailsWith<IllegalArgumentException> { AiLedger.query(snapshot, it) } }
        AiLedger.validateQuery(snapshot, query().copy(startDate = "1926-03-01"))
        AiLedger.validateQuery(snapshot, query().copy(startDate = "2024-02-29", endDate = "2024-02-29"))
    }

    @Test fun catalogContainsOnlyNamesAndIdsNeededToResolveQueries() {
        val catalog = AiLedger.catalog(snapshot)
        assertEquals(setOf("accounts", "categories"), catalog.keys)
        assertEquals(setOf("id", "name", "kind"), catalog.getValue("accounts").jsonArray.first().jsonObject.keys)
        assertEquals(setOf("id", "major", "minor"), catalog.getValue("categories").jsonArray.first().jsonObject.keys)
        assertFalse(catalog.toString().contains("PRIVATE_"))
        assertFalse(catalog.toString().contains("openingMinor"))
        assertFalse(catalog.toString().contains("500000"))
        assertFalse(catalog.toString().contains("private-id"))
    }

    @Test fun summaryIsACompleteExactAggregateWithoutPrivateRowsOrAccountBalances() {
        val before = LedgerJson.format.encodeToString(snapshot)
        val summary = AiLedger.summary(snapshot, period, LocalDate.of(2026, 3, 1))
        val totals = summary.getValue("totals").jsonObject
        assertEquals("1000.00", totals.amount("income"))
        assertEquals("350.00", totals.amount("grossExpense"))
        assertEquals("20.00", totals.amount("refund"))
        assertEquals("330.00", totals.amount("netExpense"))
        assertEquals("670.00", totals.amount("balance"))
        assertEquals(6, summary.getValue("transactionCount").jsonPrimitive.int)
        assertEquals(JsonNull, summary["comparison"])
        val food = summary.getValue("categories").jsonArray.first().jsonObject
        assertEquals("飲食", food.amount("major")); assertEquals("230.00", food.amount("netExpense"))
        assertEquals("180.00", food.getValue("children").jsonArray.first().jsonObject.amount("netExpense"))
        assertFalse(summary.toString().contains("PRIVATE_")); assertFalse(summary.toString().contains("private-id"))
        assertFalse(summary.toString().contains("openingMinor")); assertFalse(summary.toString().contains("cash"))
        assertEquals(before, LedgerJson.format.encodeToString(snapshot))
    }

    @Test fun singleMonthComparisonUsesSameElapsedDaysAndKeepsFutureEntriesOutOfComparison() {
        val rows = listOf(
            Transaction("a", "2026-01-05", TransactionType.EXPENSE, "A", 1_000, "cash", categoryId = "meal"),
            Transaction("b", "2026-01-20", TransactionType.EXPENSE, "B", 4_000, "cash", categoryId = "meal"),
            Transaction("c", "2026-02-10", TransactionType.EXPENSE, "C", 1_500, "cash", categoryId = "meal"),
            Transaction("d", "2026-02-20", TransactionType.EXPENSE, "D", 9_000, "cash", categoryId = "meal"))
        val result = AiLedger.summary(snapshot.copy(transactions = rows, trash = emptyList()), MonthRange(period.end), LocalDate.of(2026, 2, 15))
        assertEquals("15.00", result.getValue("totals").jsonObject.amount("netExpense"))
        assertEquals("15.00", result.getValue("categories").jsonArray.single().jsonObject.amount("netExpense"))
        assertEquals(1, result.getValue("transactionCount").jsonPrimitive.int)
        assertEquals("2026-02-15", result.getValue("period").jsonObject.amount("endDate"))
        val custom = AiLedger.summary(snapshot.copy(transactions = rows), period, LocalDate.of(2026, 2, 15))
        assertEquals("65.00", custom.getValue("totals").jsonObject.amount("netExpense"))
        assertEquals("2026-02-15", custom.getValue("period").jsonObject.amount("endDate"))
        assertFailsWith<IllegalArgumentException> {
            AiLedger.summary(snapshot, MonthRange(period.end), LocalDate.of(2026, 1, 31))
        }
        val comparison = result.getValue("comparison").jsonObject
        assertEquals("sameElapsedDays", comparison.amount("mode"))
        assertEquals("2026-02-15", comparison.amount("currentEndDate"))
        assertEquals("2026-01-15", comparison.amount("previousEndDate"))
        assertEquals("5.00", comparison.amount("netExpenseChange"))
        assertEquals("5.00", comparison.getValue("categories").jsonArray.single().jsonObject.amount("netExpenseChange"))
    }

    @Test fun refundOnlyMonthAndCalendarEdgesRemainExplicit() {
        val crossMonth = AiLedger.summary(snapshot, MonthRange(period.end), LocalDate.of(2026, 2, 4))
        assertEquals("30.00", crossMonth.getValue("totals").jsonObject.amount("netExpense"))
        assertEquals("20.00", crossMonth.getValue("totals").jsonObject.amount("refund"))
        assertEquals(3, crossMonth.getValue("transactionCount").jsonPrimitive.int)
        val result = AiLedger.summary(snapshot.copy(transactions = snapshot.transactions.filter { it.type in setOf(TransactionType.EXPENSE, TransactionType.REFUND) && it.id != "drink-private-id" }), MonthRange(period.end), LocalDate.of(2026, 3, 1))
        assertEquals("-20.00", result.getValue("totals").jsonObject.amount("netExpense"))
        assertEquals("-20.00", result.getValue("categories").jsonArray.single().jsonObject.amount("netExpense"))
        val first = AiLedger.summary(LedgerSnapshot(), MonthRange(YearMonth.of(1, 1)), LocalDate.of(1, 1, 15))
        assertEquals(JsonNull, first["comparison"])
        val last = AiLedger.summary(LedgerSnapshot(), MonthRange(YearMonth.of(9999, 12)), LocalDate.of(9999, 12, 31))
        assertEquals("9999-12-31", last.getValue("period").jsonObject.amount("endDate"))
    }

    @Test fun oversizedContextsFailInsteadOfTruncatingFinancialInformation() {
        val tooLong = snapshot.copy(categories = snapshot.categories.map { it.copy(major = "長".repeat(AiLedger.MAX_CONTEXT_BYTES)) })
        assertFailsWith<IllegalArgumentException> { AiLedger.catalog(tooLong) }
        assertFailsWith<IllegalArgumentException> { AiLedger.summary(tooLong, period, LocalDate.of(2026, 3, 1)) }
        assertFailsWith<IllegalArgumentException> { AiLedger.catalog(snapshot.copy(accounts = (0..AiLedger.MAX_SELECTIONS).map { Account("a$it", "a", AccountKind.BANK) })) }
    }

    @Test fun financialOverflowNeverWrapsIntoAValidLookingAnswer() {
        val large = LedgerSnapshot(accounts = listOf(Account("a", "A", AccountKind.BANK), Account("b", "B", AccountKind.BANK)), transactions = listOf(
            Transaction("a", "2026-01-01", TransactionType.INCOME, "A", Long.MAX_VALUE, toAccountId = "a"),
            Transaction("b", "2026-02-01", TransactionType.INCOME, "B", 1, toAccountId = "b")))
        assertFailsWith<IllegalArgumentException> { AiLedger.query(large, query()) }
        assertFailsWith<IllegalArgumentException> { AiLedger.summary(large, period, LocalDate.of(2026, 3, 1)) }
    }
}
