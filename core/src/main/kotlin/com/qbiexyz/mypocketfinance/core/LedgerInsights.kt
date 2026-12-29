package com.qbiexyz.mypocketfinance.core

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

data class TransactionFilter(
    val month: String? = null,
    val type: TransactionType? = null,
    val majorCategories: Set<String> = emptySet(),
    val categoryIds: Set<String> = emptySet(),
    val accountIds: Set<String> = emptySet(),
    val query: String = "",
    val period: MonthRange? = null,
    val amount: TransactionAmount? = null
)

data class TransactionTotals(
    val count: Int, val incomeMinor: Long, val expenseMinor: Long,
    val transferMinor: Long, val repaymentMinor: Long, val netMinor: Long,
    val grossExpenseMinor: Long = expenseMinor, val refundMinor: Long = 0
)

data class DayTransactions(val date: String, val transactions: List<Transaction>, val totals: TransactionTotals)
data class MonthlyCashFlow(val month: String, val incomeMinor: Long, val expenseMinor: Long, val netMinor: Long)
data class MonthComparison(
    val current: MonthlyCashFlow, val previous: MonthlyCashFlow,
    val incomeChangeMinor: Long, val expenseChangeMinor: Long,
    val partialMonth: Boolean, val elapsedDays: Int, val previousAvailable: Boolean = true
)

/** Current balances across every account, including archived accounts and credit overpayments. */
data class AssetSummary(val depositsAndCashMinor: Long, val cardDebtMinor: Long, val netMinor: Long)

object LedgerInsights {
    /** Free-text search accepts both the displayed whole dollars and the exact stored amount. */
    fun matchesMoney(minor: Long, query: String): Boolean =
        matchesMoney(BigDecimal.valueOf(minor, 2), query)

    internal fun matchesMoney(amount: BigDecimal, query: String): Boolean {
        val needle = query.trim().replace(",", "")
        if (needle.isEmpty() || needle.any { it !in '0'..'9' && it != '.' && it != '-' }) return false
        // Avoid constructing a locale formatter for every transaction on every keystroke.
        return amount.toPlainString().contains(needle) ||
            amount.setScale(0, RoundingMode.HALF_UP).toPlainString().contains(needle)
    }

    /** OR within each selected field, AND across fields; transfers match either account endpoint once. */
    fun filter(snapshot: LedgerSnapshot, filter: TransactionFilter): List<Transaction> {
        filter.month?.let(::parseMonth)
        val categories = snapshot.categories.associateBy { it.id }
        val accounts = snapshot.accounts.associateBy { it.id }
        val query = filter.query.trim()
        val searchAmount = query.isNotEmpty() && query.all { it in '0'..'9' || it == '.' || it == '-' || it == ',' }
        val categoryFiltered = filter.majorCategories.isNotEmpty() || filter.categoryIds.isNotEmpty()
        val originals = if (query.isEmpty()) emptyMap() else snapshot.transactions
            .asSequence().filter { it.type == TransactionType.EXPENSE }.associate { it.id to it.title }
        return ordered(snapshot.transactions.filter { tx ->
            val category = categories[tx.categoryId]
            val categoryMatches = !categoryFiltered || SplitTransactions.portions(tx).any {
                (filter.majorCategories.isEmpty() || categories[it.categoryId]?.major in filter.majorCategories) &&
                    (filter.categoryIds.isEmpty() || it.categoryId in filter.categoryIds)
            }
            (filter.month == null || tx.date.startsWith("${filter.month}-")) &&
                (filter.period == null || filter.period.contains(tx.date)) &&
                (filter.type == null || tx.type == filter.type || filter.type == TransactionType.EXPENSE && tx.type == TransactionType.REFUND) &&
                (filter.amount?.accepts(tx.amountMinor) != false) && categoryMatches &&
                (filter.accountIds.isEmpty() || tx.fromAccountId in filter.accountIds || tx.toAccountId in filter.accountIds) &&
                (query.isBlank() || searchAmount && matchesMoney(tx.amountMinor, query) || listOfNotNull(
                    tx.title, tx.note, tx.date, category?.major, category?.minor, originals[tx.refundedTransactionId],
                    category?.let { "${it.major} · ${it.minor}" } ?: if (tx.splits.isEmpty()) "未分類" else "拆分支出",
                    accounts[tx.fromAccountId]?.name, accounts[tx.toAccountId]?.name,
                    typeName(tx.type)
                ).any { it.contains(query, ignoreCase = true) } || tx.splits.any { part ->
                    val partCategory = categories[part.categoryId]
                    searchAmount && matchesMoney(part.amountMinor, query) || listOfNotNull(part.title, partCategory?.major,
                        partCategory?.minor, partCategory?.let { "${it.major} · ${it.minor}" })
                        .any { it.contains(query, ignoreCase = true) }
                })
        })
    }

    fun totals(transactions: List<Transaction>): TransactionTotals = calculateTotals(transactions) { it.amountMinor }

    /** Rows are already filtered. Only category selections trim expense portions, never query/date/account fields. */
    fun totals(snapshot: LedgerSnapshot, transactions: List<Transaction>, filter: TransactionFilter): TransactionTotals =
        calculateTotals(transactions) { tx ->
            if (tx.type in listOf(TransactionType.EXPENSE, TransactionType.REFUND)) SplitTransactions.categoryAmount(tx, snapshot.categories, filter.majorCategories, filter.categoryIds)
            else tx.amountMinor
        }

    private fun calculateTotals(transactions: List<Transaction>, amount: (Transaction) -> Long): TransactionTotals = exact {
        val amounts = TransactionType.entries.associateWith { type ->
            transactions.asSequence().filter { it.type == type }.fold(BigInteger.ZERO) { total, tx -> total + amount(tx).toBigInteger() }
        }
        val income = amounts.getValue(TransactionType.INCOME)
        val gross = amounts.getValue(TransactionType.EXPENSE)
        val refund = amounts.getValue(TransactionType.REFUND)
        val expense = gross - refund
        TransactionTotals(
            transactions.size, income.toLongExactCompat(), expense.toLongExactCompat(),
            amounts.getValue(TransactionType.TRANSFER).toLongExactCompat(),
            amounts.getValue(TransactionType.REPAYMENT).toLongExactCompat(),
            (income - expense).toLongExactCompat(), gross.toLongExactCompat(), refund.toLongExactCompat()
        )
    }

    /** Call with the already filtered set so daily totals and the displayed rows cannot disagree. */
    fun dailyGroups(transactions: List<Transaction>): List<DayTransactions> =
        ordered(transactions).groupBy { it.date }.map { (date, entries) -> DayTransactions(date, entries, totals(entries)) }

    /** Includes empty months; at the earliest supported year, stops at January rather than emitting year zero. */
    fun sixMonths(snapshot: LedgerSnapshot, endMonth: String): List<MonthlyCashFlow> {
        val end = parseMonth(endMonth)
        return (5L downTo 0L).map { end.minusMonths(it) }.filter { it.year >= 1 }.map { month ->
            cashFlow(snapshot, month, month.lengthOfMonth())
        }
    }

    /** Current-month comparison uses the same elapsed days, capped at the previous month's last day. */
    fun comparison(snapshot: LedgerSnapshot, month: String, today: LocalDate = LocalDate.now()): MonthComparison = exact {
        val currentMonth = parseMonth(month)
        val partial = currentMonth == YearMonth.from(today) && today.dayOfMonth < currentMonth.lengthOfMonth()
        val elapsedDays = if (partial) today.dayOfMonth else currentMonth.lengthOfMonth()
        val current = cashFlow(snapshot, currentMonth, elapsedDays)
        val previousMonth = currentMonth.minusMonths(1)
        val previousAvailable = previousMonth.year >= 1 && snapshot.transactions.any {
            it.date.take(7) == previousMonth.toString() && (!partial || it.date.takeLast(2).toInt() <= elapsedDays) &&
                it.type in setOf(TransactionType.INCOME, TransactionType.EXPENSE, TransactionType.REFUND)
        }
        val previous = if (previousMonth.year >= 1) {
            cashFlow(snapshot, previousMonth, if (partial) minOf(elapsedDays, previousMonth.lengthOfMonth()) else previousMonth.lengthOfMonth())
        } else MonthlyCashFlow("—", 0, 0, 0)
        MonthComparison(
            current, previous, Math.subtractExact(current.incomeMinor, previous.incomeMinor),
            Math.subtractExact(current.expenseMinor, previous.expenseMinor), partial, elapsedDays, previousAvailable
        )
    }

    fun assets(snapshot: LedgerSnapshot): AssetSummary = exact {
        val balances = Ledger.balances(snapshot)
        var deposits = BigInteger.ZERO
        var debt = BigInteger.ZERO
        snapshot.accounts.forEach { account ->
            val balance = balances.getValue(account.id).toBigInteger()
            if (account.kind == AccountKind.CREDIT) debt += balance else deposits += balance
        }
        AssetSummary(deposits.toLongExactCompat(), debt.toLongExactCompat(), (deposits - debt).toLongExactCompat())
    }

    /** Existing IDs, historical fields and list contents are never rewritten by display ordering. */
    fun preferredAccounts(accounts: List<Account>): List<Account> = accounts.sortedBy(::accountRank)

    fun defaultExpenseAccount(accounts: List<Account>): Account? =
        preferredAccounts(accounts.filterNot { it.archived }).firstOrNull()

    // Sorting is stable, so accounts of the same kind keep the user's existing order.
    private fun accountRank(account: Account): Int = when (account.kind) {
        AccountKind.CREDIT -> 0
        AccountKind.CASH -> 1
        AccountKind.BANK -> 2
    }

    private fun cashFlow(snapshot: LedgerSnapshot, month: YearMonth, throughDay: Int): MonthlyCashFlow {
        // Filtering dates before aggregation is important for current-month comparisons with future entries.
        val end = month.atDay(throughDay).toString()
        val amounts = totals(snapshot.transactions.filter {
            it.date.startsWith("$month-") && it.date <= end && it.type in listOf(TransactionType.INCOME, TransactionType.EXPENSE, TransactionType.REFUND)
        })
        return MonthlyCashFlow(month.toString(), amounts.incomeMinor, amounts.expenseMinor, amounts.netMinor)
    }

    private fun ordered(transactions: List<Transaction>) = transactions.sortedWith(transactionChronology.reversed())

    private fun parseMonth(value: String): YearMonth {
        require(Regex("[0-9]{4}-[0-9]{2}").matches(value)) { "月份必須是有效的 yyyy-MM" }
        return YearMonth.parse(value).also { require(it.year in 1..9999) { "月份必須介於 0001-01 與 9999-12" } }
    }

    private fun typeName(type: TransactionType) = when (type) {
        TransactionType.INCOME -> "收入"
        TransactionType.EXPENSE -> "支出"
        TransactionType.TRANSFER -> "轉帳"
        TransactionType.REPAYMENT -> "繳卡費"
        TransactionType.REFUND -> "退款"
    }

    private inline fun <T> exact(block: () -> T): T = try { block() } catch (error: ArithmeticException) {
        throw IllegalArgumentException("加總超出可顯示的金額範圍", error)
    }
}
