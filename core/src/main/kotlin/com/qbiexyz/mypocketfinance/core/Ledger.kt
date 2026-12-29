package com.qbiexyz.mypocketfinance.core

import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeParseException

data class MonthSummary(
    val incomeMinor: Long,
    val expenseMinor: Long,
    val categoryTotals: Map<String, Long>,
    val grossExpenseMinor: Long = expenseMinor,
    val refundMinor: Long = 0
)

/** All money is stored in hundredths of TWD; a positive CREDIT balance is debt. */
object Ledger {
    fun validate(snapshot: LedgerSnapshot): List<String> {
        val errors = mutableListOf<String>()
        if (snapshot.schemaVersion !in 1..CURRENT_LEDGER_VERSION) errors += "不支援的帳本格式版本：${snapshot.schemaVersion}"
        if (snapshot.schemaVersion < 11 && snapshot.usesVersionEleven()) errors += "舊版帳本不可包含固定收支連結"
        if (snapshot.schemaVersion < 10 && snapshot.usesVersionTen()) errors += "舊版帳本不可包含新版信用卡與美股資料"
        if (snapshot.schemaVersion < 9 && (snapshot.investments.any { it.us != null } || snapshot.planning.reconciliations.any { it.movements != null })) errors += "舊版帳本不可包含美股或對帳明細基準"
        if (snapshot.schemaVersion < 8 && snapshot.investments.any { it.autoSettlement }) errors += "舊版帳本不可指定自動交割日"
        if (snapshot.schemaVersion < 7 && snapshot.closeHistory != CloseHistory()) errors += "舊版帳本不可包含收盤價歷史"
        if (snapshot.schemaVersion < 7 && snapshot.investments.any { it.wholeDollarGross }) errors += "舊版帳本不可指定整元成交價金"
        ClosingPrices.validate(snapshot.closeHistory)?.let(errors::add)
        if (snapshot.schemaVersion < 6 && snapshot.investments.isNotEmpty()) errors += "舊版帳本不可包含投資紀錄"
        if (snapshot.schemaVersion < 5 && ((snapshot.transactions + snapshot.trash.map { it.transaction }).any { it.type == TransactionType.REFUND || it.refundedTransactionId != null } || snapshot.trash.any { it.groupId != null || !it.restoreWithGroup })) errors += "舊版帳本不可包含退款資料"
        if (snapshot.schemaVersion < 3 && snapshot.planning != PlanningData()) errors += "舊版帳本不可包含新版規劃資料"
        if (snapshot.schemaVersion < 4 && (snapshot.trash.isNotEmpty() || snapshot.transactions.any { it.splits.isNotEmpty() })) errors += "舊版帳本不可包含垃圾桶或拆分資料"
        if (snapshot.quickNames.size > 100) errors += "常用名稱最多 100 個"
        if (snapshot.quickNames.any { it.isBlank() || it.length > 100 || it != it.trim() }) errors += "常用名稱需為 1 至 100 個字元，且前後不可留白"
        if (snapshot.quickNames.distinct().size != snapshot.quickNames.size) errors += "常用名稱不可重複"
        checkIds("帳戶", snapshot.accounts.map { it.id }, errors)
        checkIds("分類", snapshot.categories.map { it.id }, errors)
        checkIds("交易", snapshot.transactions.map { it.id }, errors)
        checkIds("垃圾桶交易", snapshot.trash.map { it.transaction.id }, errors)
        val activeIds = snapshot.transactions.map { it.id }.toSet()
        snapshot.trash.forEach {
            if (it.transaction.id in activeIds) errors += "交易同時存在於帳本與垃圾桶：${it.transaction.id}"
            runCatching { Trash.expiresAt(it) }.exceptionOrNull()?.let { error -> errors += requireNotNull(error.message) }
        }
        checkIds("常用項目", snapshot.favorites.map { it.id }, errors)
        snapshot.accounts.forEach {
            if (it.name.isBlank()) errors += "帳戶 ${it.id} 名稱不可空白"
        }
        snapshot.categories.forEach {
            if (it.major.isBlank() || it.minor.isBlank()) errors += "分類 ${it.id} 的大小分類不可空白"
        }
        val accounts = snapshot.accounts.associateBy { it.id }
        val categories = snapshot.categories.associateBy { it.id }
        (snapshot.transactions + snapshot.trash.map { it.transaction }).forEach { transaction ->
            val label = "交易 ${transaction.id}"
            if (!isIsoDate(transaction.date)) errors += "$label 日期必須是有效的 yyyy-MM-dd"
            if (transaction.title.isBlank()) errors += "$label 標題不可空白"
            if (transaction.currency != "TWD") errors += "$label 僅支援 TWD"
            transaction.foreignCard?.let { charge ->
                if (transaction.type != TransactionType.EXPENSE || accounts[transaction.fromAccountId]?.kind != AccountKind.CREDIT || !charge.valid())
                    errors += "$label 外幣刷卡資料無效"
            }
            if (transaction.amountMinor <= 0L) errors += "$label 金額必須大於零"
            checkReferences(
                label, transaction.type, transaction.fromAccountId, transaction.toAccountId,
                transaction.categoryId, accounts, categories, false, errors,
                splitExpense = transaction.type in listOf(TransactionType.EXPENSE, TransactionType.REFUND) && transaction.splits.isNotEmpty()
            )
            if (transaction.splits.isNotEmpty()) {
                if (transaction.type !in listOf(TransactionType.EXPENSE, TransactionType.REFUND)) errors += "$label 僅支出及退款可拆分"
                if (transaction.categoryId != null) errors += "$label 拆分支出不可同時指定整筆分類"
                if (transaction.splits.size !in (if (transaction.type == TransactionType.REFUND) 1 else 2)..100) errors += "$label 拆分項目數量無效"
                checkIds("$label 拆分項目", transaction.splits.map { it.id }, errors)
                transaction.splits.forEach { part ->
                    if (part.amountMinor <= 0) errors += "$label 拆分項目 ${part.id} 金額必須大於零"
                    if (part.categoryId !in categories) errors += "$label 拆分項目 ${part.id} 分類不存在：${part.categoryId}"
                }
                val sum = transaction.splits.fold(BigInteger.ZERO) { total, part -> total + part.amountMinor.toBigInteger() }
                if (sum != transaction.amountMinor.toBigInteger()) errors += "$label 拆分合計必須等於整筆金額"
            }
        }
        snapshot.favorites.forEach { favorite ->
            val label = "常用項目 ${favorite.id}"
            if (favorite.title.isBlank()) errors += "$label 標題不可空白"
            if (favorite.amountMinor != null && favorite.amountMinor <= 0L) errors += "$label 金額必須大於零"
            // Favorites may leave required fields empty for entry time; supplied references must be valid.
            checkReferences(
                label, favorite.type, favorite.fromAccountId, favorite.toAccountId,
                favorite.categoryId, accounts, categories, true, errors
            )
        }
        errors += Refunds.validate(snapshot)
        errors += Planning.validate(snapshot)
        if (snapshot.investments.isNotEmpty()) {
            try { Investments.portfolio(snapshot) } catch (error: IllegalArgumentException) {
                errors += error.message ?: "投資紀錄無效"
            }
        }
        if (errors.isEmpty()) {
            try {
                calculateBalances(snapshot)
                snapshot.transactions.groupBy { it.date.substring(0, 7) }.values.forEach {
                    val summary = summarize(it)
                    Math.subtractExact(summary.incomeMinor, summary.expenseMinor)
                }
            } catch (_: ArithmeticException) {
                errors += "帳戶餘額或月收支加總超出可儲存的金額範圍"
            }
        }
        return errors
    }

    fun balances(snapshot: LedgerSnapshot): Map<String, Long> =
        balancesAsOf(snapshot, LocalDate.now(ZoneId.of("Asia/Taipei")))

    /** Validate the intact ledger first. Filtering the snapshot itself could orphan refunds or recurring references. */
    fun balancesAsOf(snapshot: LedgerSnapshot, date: LocalDate): Map<String, Long> {
        requireValid(snapshot)
        val cutoff = date.toString()
        return calculateBalances(snapshot, transactionThrough = cutoff, settlementThrough = cutoff)
    }

    /** Each cutoff uses the same validated snapshot; opening balances and transaction order stay identical. */
    internal fun balancesAsOf(snapshot: LedgerSnapshot, dates: List<LocalDate>): Map<LocalDate, Map<String, Long>> {
        requireValid(snapshot)
        return dates.associateWith { date ->
            val cutoff = date.toString()
            calculateBalances(snapshot, transactionThrough = cutoff, settlementThrough = cutoff)
        }
    }

    fun monthSummary(snapshot: LedgerSnapshot, month: String): MonthSummary {
        require(isIsoMonth(month)) { "月份必須是有效的 yyyy-MM" }
        requireValid(snapshot)
        return summarize(snapshot.transactions.filter { it.date.startsWith("$month-") })
    }

    fun periodSummary(snapshot: LedgerSnapshot, period: MonthRange): MonthSummary {
        requireValid(snapshot)
        return summarize(snapshot.transactions.filter { period.contains(it.date) })
    }

    /** Accepts signed plain decimal input for both transactions and opening balances. */
    fun parseAmount(text: String): Long {
        val value = text.trim()
        require(Regex("[+-]?[0-9]+(?:\\.[0-9]{1,2})?").matches(value)) { "金額需為數字，最多兩位小數" }
        return try {
            BigDecimal(value).movePointRight(2).longValueExact()
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("金額超出可儲存的範圍")
        }
    }

    fun formatAmount(minor: Long): String = BigDecimal.valueOf(minor, 2).toPlainString()

    /** Never round the editable source, even when the read-only summary displays whole dollars. */
    fun inputAmount(minor: Long): String = formatAmount(minor).removeSuffix(".00")

    private fun requireValid(snapshot: LedgerSnapshot) {
        val errors = validate(snapshot)
        require(errors.isEmpty()) { errors.joinToString("\n") }
    }

    private fun checkIds(label: String, ids: List<String>, errors: MutableList<String>) {
        ids.forEach { if (it.isBlank()) errors += "$label ID 不可空白" }
        ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach {
            errors += "$label ID 重複：$it"
        }
    }

    private fun checkReferences(
        label: String,
        type: TransactionType,
        fromId: String?,
        toId: String?,
        categoryId: String?,
        accounts: Map<String, Account>,
        categories: Map<String, Category>,
        allowIncomplete: Boolean,
        errors: MutableList<String>,
        splitExpense: Boolean = false
    ) {
        val from = fromId?.let { accounts[it] }
        val to = toId?.let { accounts[it] }
        if (fromId != null && from == null) errors += "$label 付款帳戶不存在：$fromId"
        if (toId != null && to == null) errors += "$label 收款帳戶不存在：$toId"
        if (categoryId != null && categoryId !in categories) errors += "$label 分類不存在：$categoryId"
        if (fromId != null && fromId == toId) errors += "$label 付款與收款帳戶不可相同"
        when (type) {
            TransactionType.REFUND -> {
                if (allowIncomplete) errors += "$label 退款需從原消費建立"
                if (fromId != null || toId == null) errors += "$label 退款需指定收款帳戶"
                if (!splitExpense && categoryId == null) errors += "$label 退款需對應原分類"
            }
            TransactionType.INCOME -> {
                if (fromId != null) errors += "$label 收入不可指定付款帳戶"
                if (!allowIncomplete && toId == null) errors += "$label 收入需指定收款帳戶"
                if (to?.kind == AccountKind.CREDIT) errors += "$label 收入需存入現金或銀行帳戶"
            }
            TransactionType.EXPENSE -> {
                if (!allowIncomplete && fromId == null) errors += "$label 支出需指定付款帳戶"
                if (toId != null) errors += "$label 支出不可指定收款帳戶"
                if (!allowIncomplete && !splitExpense && categoryId == null) errors += "$label 支出需指定分類"
            }
            TransactionType.TRANSFER -> {
                if (!allowIncomplete && (fromId == null || toId == null)) errors += "$label 轉帳需指定付款與收款帳戶"
                if (from?.kind == AccountKind.CREDIT || to?.kind == AccountKind.CREDIT) {
                    errors += "$label 轉帳僅限現金與銀行帳戶之間"
                }
            }
            TransactionType.REPAYMENT -> {
                if (!allowIncomplete && (fromId == null || toId == null)) errors += "$label 還款需指定付款帳戶與信用卡"
                if (from?.kind == AccountKind.CREDIT) errors += "$label 還款需從現金或銀行帳戶付款"
                if (to != null && to.kind != AccountKind.CREDIT) errors += "$label 還款收款帳戶必須是信用卡"
            }
        }
        if (type !in listOf(TransactionType.EXPENSE, TransactionType.REFUND) && categoryId != null) errors += "$label 僅支出及退款可指定分類"
    }

    private fun calculateBalances(snapshot: LedgerSnapshot, transactionThrough: String? = null, settlementThrough: String? = null): Map<String, Long> {
        val accounts = snapshot.accounts.associateBy { it.id }
        val balances = snapshot.accounts.associate { it.id to it.openingMinor }.toMutableMap()
        fun add(id: String, amount: Long) { balances[id] = Math.addExact(balances.getValue(id), amount) }
        fun subtract(id: String, amount: Long) { balances[id] = Math.subtractExact(balances.getValue(id), amount) }
        snapshot.transactions.forEach { transaction ->
            if (transactionThrough != null && transaction.date > transactionThrough) return@forEach
            val amount = transaction.amountMinor
            when (transaction.type) {
                TransactionType.REFUND -> {
                    val to = accounts.getValue(requireNotNull(transaction.toAccountId))
                    if (to.kind == AccountKind.CREDIT) subtract(to.id, amount) else add(to.id, amount)
                }
                TransactionType.INCOME -> add(requireNotNull(transaction.toAccountId), amount)
                TransactionType.EXPENSE -> {
                    val from = accounts.getValue(requireNotNull(transaction.fromAccountId))
                    if (from.kind == AccountKind.CREDIT) add(from.id, amount) else subtract(from.id, amount)
                }
                TransactionType.TRANSFER -> {
                    subtract(requireNotNull(transaction.fromAccountId), amount)
                    add(requireNotNull(transaction.toAccountId), amount)
                }
                TransactionType.REPAYMENT -> {
                    subtract(requireNotNull(transaction.fromAccountId), amount)
                    subtract(requireNotNull(transaction.toAccountId), amount)
                }
            }
        }
        snapshot.investments.forEach { event ->
            if (settlementThrough == null || event.cashDate <= settlementThrough) {
                event.bankAccountId?.let { bankId -> add(bankId, Investments.bankChange(event)) }
            }
        }
        return balances
    }

    internal fun summarize(transactions: List<Transaction>): MonthSummary {
        var income = 0L
        var expense = 0L
        var refunds = 0L
        val categories = mutableMapOf<String, Long>()
        transactions.forEach {
            when (it.type) {
                TransactionType.REFUND -> refunds = Math.addExact(refunds, it.amountMinor)
                TransactionType.INCOME -> income = Math.addExact(income, it.amountMinor)
                TransactionType.EXPENSE -> {
                    expense = Math.addExact(expense, it.amountMinor)
                    SplitTransactions.portions(it).forEach { part ->
                        categories[part.categoryId] = Math.addExact(categories[part.categoryId] ?: 0L, part.amountMinor)
                    }
                }
                TransactionType.TRANSFER, TransactionType.REPAYMENT -> Unit
            }
        }
        return MonthSummary(income, Math.subtractExact(expense, refunds), categories, expense, refunds)
    }

    private fun isIsoDate(value: String): Boolean = try {
        Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value) && LocalDate.parse(value).year in 1..9999
    } catch (_: DateTimeParseException) { false }

    private fun isIsoMonth(value: String): Boolean = try {
        Regex("[0-9]{4}-[0-9]{2}").matches(value) && YearMonth.parse(value).year in 1..9999
    } catch (_: DateTimeParseException) { false }
}

/** Read-back verification: never adjusts an opening balance to hide an import difference. */
object SnapshotChecks {
    fun compare(expected: LedgerSnapshot, actual: LedgerSnapshot): List<String> {
        val errors = mutableListOf<String>()
        errors += Ledger.validate(expected).map { "來源：$it" }
        errors += Ledger.validate(actual).map { "讀回：$it" }
        // Supported versions share their financial fields; new metadata is checked separately below.
        if (expected.schemaVersion != actual.schemaVersion && (expected.schemaVersion !in 1..CURRENT_LEDGER_VERSION || actual.schemaVersion !in 1..CURRENT_LEDGER_VERSION)) errors += "帳本格式版本不一致"
        compareItems("帳戶", expected.accounts, actual.accounts, { it.id }, errors)
        compareItems("分類", expected.categories, actual.categories, { it.id }, errors)
        compareItems("交易", expected.transactions, actual.transactions, { it.id }, errors)
        compareItems("垃圾桶交易", expected.trash, actual.trash, { it.transaction.id }, errors)
        compareItems("常用項目", expected.favorites, actual.favorites, { it.id }, errors)
        compareItems("固定收支", expected.planning.rules, actual.planning.rules, { it.id }, errors)
        compareItems("固定收支紀錄", expected.planning.occurrences, actual.planning.occurrences, { it.id }, errors)
        compareItems("預算", expected.planning.budgets, actual.planning.budgets, { it.id }, errors)
        compareItems("儲蓄目標", expected.planning.goals, actual.planning.goals, { it.id }, errors)
        compareItems("對帳紀錄", expected.planning.reconciliations, actual.planning.reconciliations, { it.id }, errors)
        if (expected.quickNames != actual.quickNames) errors += "常用名稱或排序不一致"
        if (expected.planning.cardSetup != actual.planning.cardSetup || expected.planning.cardBills.toSet() != actual.planning.cardBills.toSet())
            errors += "信用卡扣繳設定或帳單不一致"
        if (expected.investments != actual.investments) errors += "投資紀錄的欄位或順序不一致"
        if (expected.closeHistory.startedOn != actual.closeHistory.startedOn ||
            expected.closeHistory.prices.toSet() != actual.closeHistory.prices.toSet() ||
            expected.closeHistory.usPrices.toSet() != actual.closeHistory.usPrices.toSet() ||
            expected.closeHistory.coverage.toSet() != actual.closeHistory.coverage.toSet()) errors += "收盤價或同步期間不一致"
        // Only calculate totals for structurally valid snapshots.
        if (Ledger.validate(expected).isEmpty() && Ledger.validate(actual).isEmpty()) {
            if (Ledger.balances(expected) != Ledger.balances(actual)) errors += "帳戶餘額不一致"
            val months = (expected.transactions + actual.transactions).map { it.date.substring(0, 7) }.toSet()
            months.forEach {
                if (Ledger.monthSummary(expected, it) != Ledger.monthSummary(actual, it)) errors += "$it 月收支或分類金額不一致"
            }
        }
        return errors
    }

    private fun <T> compareItems(
        label: String,
        expected: List<T>,
        actual: List<T>,
        id: (T) -> String,
        errors: MutableList<String>
    ) {
        if (expected.size != actual.size) errors += "$label 筆數不一致：來源 ${expected.size}，讀回 ${actual.size}"
        val expectedById = expected.associateBy(id)
        val actualById = actual.associateBy(id)
        (expectedById.keys - actualById.keys).forEach { errors += "$label 遺漏：$it" }
        (actualById.keys - expectedById.keys).forEach { errors += "$label 多出：$it" }
        (expectedById.keys intersect actualById.keys).forEach {
            if (expectedById[it] != actualById[it]) errors += "$label $it 欄位不一致"
        }
    }
}
