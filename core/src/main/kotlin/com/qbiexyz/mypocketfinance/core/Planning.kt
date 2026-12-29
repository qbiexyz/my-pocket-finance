package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.encodeToString
import java.math.BigInteger
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Planning metadata never changes money except for an explicitly confirmed recurring entry. */
object Planning {
    private val taipei = ZoneId.of("Asia/Taipei")
    internal val lastDate = LocalDate.of(9999, 12, 31)

    /** Pure structural checks: no calls to Ledger.validate/balances or LedgerInsights.assets. */
    fun validate(snapshot: LedgerSnapshot): List<String> {
        val data = snapshot.planning
        val errors = mutableListOf<String>()
        errors += CardStatements.validate(snapshot)
        checkIds("固定收支", data.rules.map { it.id }, errors)
        checkIds("固定收支紀錄", data.occurrences.map { it.id }, errors)
        checkIds("預算", data.budgets.map { it.id }, errors)
        checkIds("儲蓄目標", data.goals.map { it.id }, errors)
        checkIds("對帳紀錄", data.reconciliations.map { it.id }, errors)
        val accounts = snapshot.accounts.associateBy { it.id }
        val categories = snapshot.categories.associateBy { it.id }
        data.rules.forEach { rule ->
            val label = "固定收支 ${rule.id}"
            if (rule.title.isBlank()) errors += "$label 名稱不可空白"
            if (rule.amountMinor <= 0) errors += "$label 金額必須大於零"
            if (parseDateOrNull(rule.startDate) == null) errors += "$label 起始日必須是有效的 yyyy-MM-dd"
            val account = accounts[rule.accountId]
            if (account == null) errors += "$label 帳戶不存在"
            when (rule.type) {
                TransactionType.INCOME -> {
                    if (account?.kind == AccountKind.CREDIT) errors += "$label 收入需存入現金或銀行帳戶"
                    if (rule.categoryId != null) errors += "$label 僅支出可指定分類"
                }
                TransactionType.EXPENSE -> if (rule.categoryId == null || rule.categoryId !in categories) {
                    errors += "$label 支出需指定存在的分類"
                }
                else -> errors += "$label 僅支援收入或支出"
            }
        }
        val rules = data.rules.associateBy { it.id }
        if (data.occurrences.map { it.ruleId to it.dueDate }.distinct().size != data.occurrences.size) {
            errors += "固定收支同一期不可重複處理"
        }
        val usedIds = hashSetOf<String>()
        data.occurrences.forEach { occurrence ->
            val label = "固定收支紀錄 ${occurrence.id}"
            val rule = rules[occurrence.ruleId]
            val date = parseDateOrNull(occurrence.dueDate)
            if (rule == null) errors += "$label 規則不存在"
            if (date == null) errors += "$label 到期日必須是有效的 yyyy-MM-dd"
            if (rule != null && date != null && parseDateOrNull(rule.startDate) != null && !isScheduled(rule, date)) {
                errors += "$label 到期日不符合固定收支週期"
            }
            if (occurrence.id != occurrenceId(occurrence.ruleId, occurrence.dueDate)) errors += "$label ID 不符合固定收支與到期日"
            if (occurrence.transactionId != null && !usedIds.add(occurrence.transactionId)) {
                errors += "$label 同一筆交易不可連結多個期次"
            }
            if (occurrence.status != OccurrenceStatus.LINKED && occurrence.link != null) {
                errors += "$label 非連結紀錄不可指定交易快照"
            }
            if (occurrence.exemptType != null && (occurrence.status != OccurrenceStatus.SKIPPED ||
                    occurrence.exemptType !in listOf(TransactionType.EXPENSE, TransactionType.INCOME))) {
                errors += "$label 免付或免收類型不正確"
            }
            when (occurrence.status) {
                OccurrenceStatus.CONFIRMED -> if (occurrence.transactionId != transactionId(occurrence.ruleId, occurrence.dueDate)) {
                    errors += "$label 確認交易 ID 不正確"
                }
                OccurrenceStatus.SKIPPED -> if (occurrence.transactionId != null) errors += "$label 略過紀錄不可指定交易"
                OccurrenceStatus.LINKED -> {
                    val link = occurrence.link
                    val paid = link?.let { parseDateOrNull(it.date) }
                    if (occurrence.transactionId.isNullOrBlank() || link == null || link.accountId !in accounts ||
                        link.type !in listOf(TransactionType.EXPENSE, TransactionType.INCOME) || link.amountMinor <= 0 ||
                        date == null || paid == null || kotlin.math.abs(ChronoUnit.DAYS.between(date, paid)) > RecurringPayments.WINDOW_DAYS
                    ) errors += "$label 既有交易連結不完整或日期超出範圍"
                }
            }
            // Later transaction edits, refunds or deletion must never trigger an automatic second payment.
        }
        if (data.budgets.map { it.month to it.major }.distinct().size != data.budgets.size) errors += "同月份與大分類的預算不可重複"
        data.budgets.forEach { budget ->
            if (parseMonthOrNull(budget.month) == null) errors += "預算 ${budget.id} 月份必須是有效的 yyyy-MM"
            if (budget.major != null && budget.major.isBlank()) errors += "預算 ${budget.id} 大分類不可空白"
            if (budget.limitMinor <= 0) errors += "預算 ${budget.id} 金額必須大於零"
        }
        data.goals.forEach { goal ->
            if (goal.name.isBlank()) errors += "儲蓄目標 ${goal.id} 名稱不可空白"
            if (goal.targetMinor <= 0) errors += "儲蓄目標 ${goal.id} 目標金額必須大於零"
            if (goal.allocatedMinor < 0) errors += "儲蓄目標 ${goal.id} 已分配金額不可小於零"
            if (goal.targetDate != null && parseDateOrNull(goal.targetDate) == null) errors += "儲蓄目標 ${goal.id} 日期必須是有效的 yyyy-MM-dd"
        }
        data.reconciliations.forEach { record ->
            if (record.accountId !in accounts) errors += "對帳紀錄 ${record.id} 帳戶不存在"
            if (runCatching { Instant.parse(record.checkedAt) }.isFailure) errors += "對帳紀錄 ${record.id} 時間無效"
            if (!Regex("[0-9a-f]{64}").matches(record.fingerprint)) errors += "對帳紀錄 ${record.id} 指紋無效"
            if (!ReconciliationChanges.valid(record)) errors += "對帳紀錄 ${record.id} 逐筆基準與帳本餘額不符或格式無效"
        }
        if (errors.isEmpty()) {
            try {
                allocatedTotal(data).toLongExactCompat()
                data.budgets.forEach { calculateBudgetProgress(snapshot, it) }
            } catch (_: ArithmeticException) {
                errors += "規劃金額加總超出可儲存的範圍"
            }
        }
        return errors
    }

    /** A display limit only: unreturned dates remain pending and are never marked processed. */
    fun pending(snapshot: LedgerSnapshot, through: LocalDate, from: LocalDate? = null, limit: Int = 200): List<DueOccurrence> {
        requireValid(snapshot)
        return PlanningProjection(snapshot).due(through, from, limit)
    }

    /** Earliest unprocessed occurrence per active rule, without the pending-list display limit. */
    fun nextOccurrences(snapshot: LedgerSnapshot): Map<String, String> {
        requireValid(snapshot)
        return PlanningProjection(snapshot).nextOccurrences()
    }

    fun saveRule(snapshot: LedgerSnapshot, rule: RecurringRule): LedgerSnapshot {
        val existing = snapshot.planning.rules.find { it.id == rule.id }
        if (existing != null && snapshot.planning.occurrences.any { it.ruleId == rule.id }) {
            require(existing.startDate == rule.startDate && existing.frequency == rule.frequency) {
                "已有處理紀錄，無法變更起始日或週期；請暫停此規則並新增規則"
            }
        }
        return checked(snapshot.withPlanning(snapshot.planning.copy(rules = upsert(snapshot.planning.rules, rule) { it.id })))
    }

    fun confirm(
        snapshot: LedgerSnapshot, ruleId: String, dueDate: String, amountMinor: Long,
        transactionDate: String, today: LocalDate = LocalDate.now(taipei)
    ): LedgerSnapshot {
        val rule = actionableRule(snapshot, ruleId, dueDate, today)
        require(amountMinor > 0) { "確認金額必須大於零" }
        val enteredDate = requireNotNull(parseDateOrNull(transactionDate)) { "交易日期必須是有效的 yyyy-MM-dd" }
        require(enteredDate <= today) { "交易日期不可晚於今天" }
        val account = snapshot.accounts.first { it.id == rule.accountId }
        require(!account.archived) { "此帳戶已封存；請編輯固定收支並改選使用中的帳戶" }
        rule.categoryId?.let { id ->
            require(!snapshot.categories.first { it.id == id }.archived) { "此分類已封存；請編輯固定收支並改選使用中的分類" }
        }
        val id = transactionId(rule.id, dueDate)
        require(snapshot.transactions.none { it.id == id } && snapshot.trash.none { it.transaction.id == id }) { "此期交易已存在，無法重複確認" }
        val now = Instant.now().toString()
        val transaction = Transaction(
            id = id, date = transactionDate, type = rule.type, title = rule.title, amountMinor = amountMinor,
            fromAccountId = if (rule.type == TransactionType.EXPENSE) rule.accountId else null,
            toAccountId = if (rule.type == TransactionType.INCOME) rule.accountId else null,
            categoryId = rule.categoryId, createdAt = now, updatedAt = now,
            source = mapOf("recurringRuleId" to rule.id, "recurringDueDate" to dueDate)
        )
        val occurrence = RecurringOccurrence(occurrenceId(rule.id, dueDate), rule.id, dueDate, OccurrenceStatus.CONFIRMED, id)
        return checked(snapshot.withPlanning(snapshot.planning.copy(occurrences = snapshot.planning.occurrences + occurrence))
            .copy(transactions = snapshot.transactions + transaction))
    }

    /** Record a decision about an existing payment. Never edit or regenerate that transaction. */
    fun link(
        snapshot: LedgerSnapshot, item: DueOccurrence, review: RecurringMatch,
        today: LocalDate = LocalDate.now(taipei)
    ): LedgerSnapshot {
        val rule = actionableRule(snapshot, item.rule.id, item.dueDate, today)
        require(rule == item.rule) { "固定收支已變更，請重新核對本期。" }
        require(review in RecurringPayments(snapshot, today).candidates(item)) {
            "這筆交易已變更或無法連結，請重新選擇。"
        }
        val occurrence = RecurringOccurrence(
            occurrenceId(rule.id, item.dueDate), rule.id, item.dueDate,
            OccurrenceStatus.LINKED, review.transaction.id, review.link()
        )
        return checked(snapshot.withPlanning(snapshot.planning.copy(occurrences = snapshot.planning.occurrences + occurrence)))
    }

    fun unlink(snapshot: LedgerSnapshot, expected: RecurringOccurrence): LedgerSnapshot {
        requireValid(snapshot)
        require(expected.status == OccurrenceStatus.LINKED && expected in snapshot.planning.occurrences) {
            "此期連結已變更，請重新核對。"
        }
        return checked(snapshot.withPlanning(snapshot.planning.copy(occurrences = snapshot.planning.occurrences - expected)))
    }

    fun skip(snapshot: LedgerSnapshot, ruleId: String, dueDate: String, today: LocalDate = LocalDate.now(taipei)): LedgerSnapshot {
        val rule = actionableRule(snapshot, ruleId, dueDate, today)
        val occurrence = RecurringOccurrence(occurrenceId(ruleId, dueDate), ruleId, dueDate, OccurrenceStatus.SKIPPED, exemptType = rule.type)
        return checked(snapshot.withPlanning(snapshot.planning.copy(occurrences = snapshot.planning.occurrences + occurrence)))
    }

    /** Reopens only a skipped occurrence; paused rules and financial rows remain untouched. */
    fun undoSkip(snapshot: LedgerSnapshot, ruleId: String, dueDate: String): LedgerSnapshot {
        requireValid(snapshot)
        val occurrence = requireNotNull(snapshot.planning.occurrences.find { it.ruleId == ruleId && it.dueDate == dueDate }) { "找不到此期略過紀錄" }
        require(occurrence.status == OccurrenceStatus.SKIPPED) { "已確認入帳的固定收支不可撤回略過" }
        return checked(snapshot.withPlanning(snapshot.planning.copy(
            occurrences = snapshot.planning.occurrences.filterNot { it.id == occurrence.id }
        )))
    }

    fun saveBudget(snapshot: LedgerSnapshot, budget: MonthlyBudget): LedgerSnapshot =
        checked(snapshot.withPlanning(snapshot.planning.copy(budgets = upsert(snapshot.planning.budgets, budget) { it.id })))

    fun budgetProgress(snapshot: LedgerSnapshot, budget: MonthlyBudget): BudgetProgress = exact {
        requireNotNull(parseMonthOrNull(budget.month)) { "月份必須是有效的 yyyy-MM" }
        require(budget.limitMinor > 0 && (budget.major == null || budget.major.isNotBlank())) { "預算金額或大分類無效" }
        requireValid(snapshot)
        calculateBudgetProgress(snapshot, budget)
    }

    fun saveGoal(snapshot: LedgerSnapshot, goal: SavingsGoal): LedgerSnapshot {
        val existing = snapshot.planning.goals.find { it.id == goal.id }
        require(goal.allocatedMinor == (existing?.allocatedMinor ?: 0L)) { "請使用分配或退回功能調整已分配金額；新目標必須從零開始" }
        return checked(snapshot.withPlanning(snapshot.planning.copy(goals = upsert(snapshot.planning.goals, goal) { it.id })))
    }

    fun allocate(snapshot: LedgerSnapshot, goalId: String, deltaMinor: Long): LedgerSnapshot = exact {
        requireValid(snapshot)
        val goal = requireNotNull(snapshot.planning.goals.find { it.id == goalId }) { "儲蓄目標不存在" }
        val amount = Math.addExact(goal.allocatedMinor, deltaMinor)
        require(amount >= 0) { "退回金額不可超過此目標已分配金額" }
        if (deltaMinor > 0) require(deltaMinor <= availableToAllocate(snapshot)) { "可分配的現金與存款不足；請減少金額或先退回其他目標的分配" }
        checked(snapshot.withPlanning(snapshot.planning.copy(goals = snapshot.planning.goals.map {
            if (it.id == goalId) it.copy(allocatedMinor = amount) else it
        })))
    }

    /** Negative means later spending has exceeded the liquid funds supporting previous allocations. */
    fun availableToAllocate(snapshot: LedgerSnapshot): Long = exact {
        val liquid = LedgerInsights.assets(snapshot).depositsAndCashMinor.coerceAtLeast(0).toBigInteger()
        (liquid - allocatedTotal(snapshot.planning)).toLongExactCompat()
    }

    fun suggestedMonthly(goal: SavingsGoal, today: LocalDate): Long = exact {
        requireDateRange(today)
        require(goal.targetMinor > 0 && goal.allocatedMinor >= 0) { "儲蓄目標金額無效" }
        val remaining = (goal.targetMinor.toBigInteger() - goal.allocatedMinor.toBigInteger()).max(BigInteger.ZERO)
        val target = goal.targetDate?.let { requireNotNull(parseDateOrNull(it)) { "目標日期無效" } }
        val months = if (target == null || target < today) 1L else ChronoUnit.MONTHS.between(YearMonth.from(today), YearMonth.from(target)) + 1
        val divisor = months.toBigInteger()
        ((remaining + divisor - BigInteger.ONE) / divisor).toLongExactCompat()
    }

    /** Ordering and export timestamps have no bearing on whether the financial baseline changed. */
    fun fingerprint(snapshot: LedgerSnapshot, accountId: String, through: LocalDate = LocalDate.now(taipei)): String {
        val account = requireNotNull(snapshot.accounts.find { it.id == accountId }) { "對帳帳戶不存在" }
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
            digest.update(':'.code.toByte())
            digest.update(bytes)
        }
        add(account.id)
        add(account.kind.name)
        add(account.openingMinor.toString())
        snapshot.transactions.filter { it.date <= through.toString() && (it.fromAccountId == accountId || it.toAccountId == accountId) }.sortedBy { it.id }.forEach {
            add(LedgerJson.format.encodeToString(it.copy(source = it.source.toSortedMap())))
        }
        val cutoff = through.toString()
        snapshot.investments.filter { it.bankAccountId == accountId && ReconciliationChanges.posted(it, cutoff) }.sortedBy { it.id }.forEach {
            add(LedgerJson.format.encodeToString(it.copy(autoSettlement = false)))
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun reconcile(snapshot: LedgerSnapshot, accountId: String, actualMinor: Long, expectedFingerprint: String): LedgerSnapshot {
        val now = Instant.now()
        val today = now.atZone(taipei).toLocalDate()
        val balances = Ledger.balancesAsOf(snapshot, today)
        val current = fingerprint(snapshot, accountId, today)
        require(current == expectedFingerprint) { "帳務已變動，請重新檢查最新餘額後再儲存對帳" }
        val record = Reconciliation(UUID.randomUUID().toString(), accountId, now.toString(), balances.getValue(accountId), actualMinor,
            current, ReconciliationChanges.capture(snapshot, accountId, today))
        val history = snapshot.planning.reconciliations.map {
            if (it.accountId == accountId && it.movements != null) it.copy(movements = null) else it
        }
        return checked(snapshot.withPlanning(snapshot.planning.copy(reconciliations = history + record)))
    }

    fun isCurrent(snapshot: LedgerSnapshot, record: Reconciliation): Boolean =
        runCatching { fingerprint(snapshot, record.accountId) == record.fingerprint }.getOrDefault(false)

    private fun actionableRule(snapshot: LedgerSnapshot, ruleId: String, dueDate: String, today: LocalDate): RecurringRule {
        requireDateRange(today)
        requireValid(snapshot)
        val rule = requireNotNull(snapshot.planning.rules.find { it.id == ruleId }) { "固定收支不存在" }
        require(rule.active) { "此固定收支已暫停，請先恢復" }
        val date = requireNotNull(parseDateOrNull(dueDate)) { "到期日必須是有效的 yyyy-MM-dd" }
        require(date <= today && isScheduled(rule, date)) { "只能處理今天以前且符合週期的固定收支" }
        require(snapshot.planning.occurrences.none { it.ruleId == ruleId && it.dueDate == dueDate }) { "此期固定收支已處理，無法再次確認或略過" }
        return rule
    }

    internal fun calculateBudgetProgress(snapshot: LedgerSnapshot, budget: MonthlyBudget, through: String? = null): BudgetProgress {
        val month = YearMonth.parse(budget.month)
        val categories = snapshot.categories.associateBy { it.id }
        fun matches(categoryId: String?) = budget.major == null || categories[categoryId]?.major == budget.major
        val spent = snapshot.transactions.asSequence().filter {
            it.type in listOf(TransactionType.EXPENSE, TransactionType.REFUND) && it.date.startsWith("${budget.month}-") &&
                (through == null || it.date <= through)
        }.fold(BigInteger.ZERO) { total, tx ->
            val amount = if (budget.major == null) tx.amountMinor.toBigInteger()
            else SplitTransactions.portions(tx).filter { matches(it.categoryId) }
                .fold(BigInteger.ZERO) { amount, part -> amount + part.amountMinor.toBigInteger() }
            total + if (tx.type == TransactionType.REFUND) -amount else amount
        }
        val processed = snapshot.planning.occurrences.map { it.ruleId to it.dueDate }.toHashSet()
        var planned = BigInteger.ZERO
        snapshot.planning.rules.filter { it.active && it.type == TransactionType.EXPENSE && matches(it.categoryId) }.forEach { rule ->
            scheduledDates(rule, month.atDay(1), month.atEndOfMonth()).forEach { date ->
                if ((rule.id to date.toString()) !in processed) planned += rule.amountMinor.toBigInteger()
            }
        }
        return BudgetProgress(spent.toLongExactCompat(), planned.toLongExactCompat(), (budget.limitMinor.toBigInteger() - spent).toLongExactCompat())
    }

    /** Jump directly to the requested period; each date is derived from the original anchor. */
    internal fun scheduledDates(rule: RecurringRule, from: LocalDate, through: LocalDate): Sequence<LocalDate> = sequence {
        val start = LocalDate.parse(rule.startDate)
        val first = maxOf(start, from)
        if (first > through) return@sequence
        var index = indexNear(rule.frequency, start, first)
        val lastIndex = indexNear(rule.frequency, start, minOf(through, lastDate))
        while (index <= lastIndex) {
            val date = dateAt(rule.frequency, start, index)
            if (date > through) break
            if (date >= first) yield(date)
            index++
        }
    }

    private fun isScheduled(rule: RecurringRule, date: LocalDate): Boolean {
        val start = LocalDate.parse(rule.startDate)
        return date >= start && dateAt(rule.frequency, start, indexNear(rule.frequency, start, date)) == date
    }

    private fun indexNear(frequency: RecurrenceFrequency, start: LocalDate, date: LocalDate): Long = when (frequency) {
        RecurrenceFrequency.WEEKLY -> ChronoUnit.DAYS.between(start, date) / 7
        RecurrenceFrequency.MONTHLY -> ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(date))
        RecurrenceFrequency.YEARLY -> (date.year - start.year).toLong()
    }

    private fun dateAt(frequency: RecurrenceFrequency, start: LocalDate, index: Long): LocalDate = when (frequency) {
        RecurrenceFrequency.WEEKLY -> start.plusWeeks(index)
        RecurrenceFrequency.MONTHLY -> start.plusMonths(index)
        RecurrenceFrequency.YEARLY -> start.plusYears(index)
    }

    private fun occurrenceId(ruleId: String, dueDate: String) = stableId("occurrence", ruleId, dueDate)
    private fun transactionId(ruleId: String, dueDate: String) = stableId("transaction", ruleId, dueDate)
    private fun stableId(kind: String, ruleId: String, dueDate: String) =
        UUID.nameUUIDFromBytes("planning:$kind:${ruleId.length}:$ruleId:$dueDate".toByteArray(Charsets.UTF_8)).toString()

    private fun allocatedTotal(data: PlanningData): BigInteger = data.goals.fold(BigInteger.ZERO) { total, goal -> total + goal.allocatedMinor.toBigInteger() }

    private fun LedgerSnapshot.withPlanning(data: PlanningData) = currentFormat().copy(planning = data)
    private fun checked(snapshot: LedgerSnapshot): LedgerSnapshot = snapshot.also(::requireValid)
    private fun requireValid(snapshot: LedgerSnapshot) {
        val errors = Ledger.validate(snapshot)
        require(errors.isEmpty()) { errors.joinToString("\n") }
    }
    private fun <T> upsert(items: List<T>, value: T, id: (T) -> String): List<T> =
        if (items.any { id(it) == id(value) }) items.map { if (id(it) == id(value)) value else it } else items + value

    private fun checkIds(label: String, ids: List<String>, errors: MutableList<String>) {
        if (ids.any { it.isBlank() }) errors += "$label ID 不可空白"
        if (ids.distinct().size != ids.size) errors += "$label ID 不可重複"
    }
    internal fun requireDateRange(date: LocalDate) = require(date.year in 1..9999) { "日期必須介於 0001-01-01 與 9999-12-31" }
    private fun parseDateOrNull(value: String): LocalDate? = runCatching {
        require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value))
        LocalDate.parse(value).also(::requireDateRange)
    }.getOrNull()
    private fun parseMonthOrNull(value: String): YearMonth? = runCatching {
        require(Regex("[0-9]{4}-[0-9]{2}").matches(value))
        YearMonth.parse(value).also { require(it.year in 1..9999) }
    }.getOrNull()
    private inline fun <T> exact(block: () -> T): T = try { block() } catch (error: ArithmeticException) {
        throw IllegalArgumentException("規劃金額加總超出可儲存的範圍", error)
    }
}
