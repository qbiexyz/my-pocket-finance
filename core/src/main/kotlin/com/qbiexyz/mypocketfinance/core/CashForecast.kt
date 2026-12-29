package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger
import java.time.LocalDate

enum class ForecastKind { TRANSACTION, INVESTMENT, BILL, RECURRING }

data class ForecastItem(
    val label: String,
    val amountMinor: Long?,
    val kind: ForecastKind,
    val sourceId: String,
    val isSettlement: Boolean = false,
    val executed: Boolean = true,
    val possibleCardPaymentMinor: Long = 0L,
    // A past or missing trade settlement date can land on today's row. Preserve the actual group.
    val settlementGroup: String? = null
)

data class OverdueExpenses(
    val count: Int = 0, val amountMinor: BigInteger = BigInteger.ZERO, val oldest: DueOccurrence? = null
)

data class AccountForecastDay(
    val accountId: String,
    val date: LocalDate,
    val knownBalanceMinor: BigInteger,
    val conservativeMinor: BigInteger,
    val netMinor: BigInteger,
    val items: List<ForecastItem>,
    val unknown: Boolean,
    val belowThreshold: Boolean,
    // Today's known settlements are already in the opening balance. Retain context without reposting.
    val postedCount: Int = 0,
    val postedNetMinor: BigInteger = BigInteger.ZERO,
    val safetyMinor: Long? = null,
    val overdue: OverdueExpenses = OverdueExpenses(),
    val unverifiedCardMinor: BigInteger = BigInteger.ZERO,
    val openingDay: Boolean = false,
    val debitAlreadyPosted: Boolean = false
) {
    val hasSettlement: Boolean get() = postedCount > 0 || items.any { it.isSettlement }
    val hasActivity: Boolean get() = postedCount > 0 || items.isNotEmpty()
    val balanceMinor: BigInteger? get() = knownBalanceMinor.takeUnless { unknown }
    val hasDebit: Boolean get() = debitAlreadyPosted || postedNetMinor.signum() < 0 || items.any { (it.amountMinor ?: 0L) < 0L }
    val knownGapMinor: BigInteger get() = (-conservativeMinor).max(BigInteger.ZERO)
    val safetyGapMinor: BigInteger? get() = safetyMinor?.let { (it.toBigInteger() - conservativeMinor).max(BigInteger.ZERO) }
    val overdueGapMinor: BigInteger get() = (overdue.amountMinor - conservativeMinor).max(BigInteger.ZERO)
    val possibleGapMinor: BigInteger get() = (overdue.amountMinor + unverifiedCardMinor - conservativeMinor).max(BigInteger.ZERO)
    val warnLow: Boolean get() = safetyMinor != null && belowThreshold && hasDebit
    val showInDetails: Boolean get() = hasActivity || openingDay && (overdue.count > 0 || conservativeMinor.signum() < 0 || warnLow)
    val risk: Int get() = when {
        conservativeMinor.signum() < 0 -> 4
        unknown -> 3
        possibleGapMinor.signum() > 0 -> 2
        warnLow -> 1
        else -> 0
    }
}

/** Forecasts are read-only. Today's posted movements are already in the initial bank balances. */
object CashForecast {
    const val DEFAULT_THRESHOLD_MINOR = 500_000L

    /** Today plus [days] future calendar days, one row per bank and day, sorted by date. */
    fun days(
        snapshot: LedgerSnapshot, today: LocalDate, days: Int = 7,
        thresholdMinor: Long = DEFAULT_THRESHOLD_MINOR, defaultSettlementId: String? = null
    ): List<AccountForecastDay> {
        require(days >= 0 && thresholdMinor >= 0L)
        val end = today.plusDays(days.toLong())
        val first = today.toString()
        val last = end.toString()
        val banks = snapshot.accounts.filter { it.kind == AccountKind.BANK }.associateBy { it.id }
        val opening = Ledger.balancesAsOf(snapshot, today)
        val calendar = mutableMapOf<Pair<String, String>, MutableList<ForecastItem>>()
        fun add(accountId: String, date: String, item: ForecastItem) {
            if (date <= last && accountId in banks) {
                calendar.getOrPut(accountId to maxOf(date, first)) { mutableListOf() }.add(item)
            }
        }
        val postedDebits = mutableSetOf<String>()
        for (tx in snapshot.transactions) {
            if (tx.date == first) tx.fromAccountId?.let { if (it in banks) postedDebits.add(it) }
            if (tx.date <= first || tx.date > last) continue
            for (id in listOfNotNull(tx.fromAccountId, tx.toAccountId)) {
                val account = banks[id] ?: continue
                add(id, tx.date, ForecastItem(tx.title, AccountLedger.change(account, tx), ForecastKind.TRANSACTION, tx.id))
            }
        }
        val posted = mutableMapOf<String, MutableList<InvestmentEvent>>()
        for (event in snapshot.investments) {
            val id = event.bankAccountId ?: continue
            val unknown = event.awaitingTwdSettlement
            if (!unknown && event.cashDate == first && Investments.bankChange(event) < 0L) postedDebits.add(id)
            if (!unknown && event.cashDate == first && event.kind in setOf(InvestmentKind.BUY, InvestmentKind.SELL))
                posted.getOrPut(id) { mutableListOf() }.add(event)
            if ((!unknown && event.cashDate <= first) || event.cashDate > last) continue
            val label = when (event.kind) {
                InvestmentKind.BUY -> "買進交割"
                InvestmentKind.SELL -> "賣出交割"
                InvestmentKind.DIVIDEND -> "股息預計入帳"
                InvestmentKind.DEPOSIT -> "券商入金"
                InvestmentKind.WITHDRAW -> "券商出金"
                InvestmentKind.QUOTE -> continue
            }
            val settlement = event.kind == InvestmentKind.BUY || event.kind == InvestmentKind.SELL
            val title = listOf(event.symbol, label, if (event.date > first) "預登" else "", if (unknown) "台幣待確認" else "").filter(String::isNotBlank).joinToString(" ")
            add(id, event.cashDate, ForecastItem(title, if (unknown) null else Investments.bankChange(event),
                ForecastKind.INVESTMENT, event.id, settlement, event.date <= first,
                settlementGroup = if (unknown) event.settlementDate.orEmpty() else null))
        }

        val names = snapshot.accounts.associate { it.id to it.name }
        for (projection in CardStatements.projections(snapshot, today)) {
            val bill = projection.bill
            if (bill.dueDate > last || bill.actualMinor == 0L) continue
            val label = names.getValue(bill.cardId) + if (bill.dueDate < first) " 逾期待核對" else " 帳單待扣"
            add(bill.bankId, bill.dueDate, ForecastItem(label, -projection.remainingMinor, ForecastKind.BILL, "${bill.cardId}:${bill.month}",
                possibleCardPaymentMinor = projection.matchedMinor))
        }

        val plans = PlanningProjection(snapshot)
        val late = mutableMapOf<String, OverdueExpenses>()
        for ((item, matched) in plans.pending(null, today.minusDays(1), banks.keys, expensesOnly = true, asOf = today)) {
            if (matched) continue
            val id = item.rule.accountId
            val prior = late[id] ?: OverdueExpenses()
            val oldest = prior.oldest
            late[id] = OverdueExpenses(prior.count + 1, prior.amountMinor + item.rule.amountMinor.toBigInteger(),
                if (oldest == null || item.dueDate < oldest.dueDate) item else oldest)
        }
        for ((item, matched) in plans.pending(today, end, banks.keys, asOf = today)) {
            if (matched) continue
            val (rule, date) = item
            val amount = if (rule.type == TransactionType.INCOME) rule.amountMinor else -rule.amountMinor
            add(rule.accountId, date, ForecastItem("固定 · ${rule.title}", amount, ForecastKind.RECURRING, rule.id))
        }

        val settlementAccounts = posted.keys.toMutableSet()
        defaultSettlementId?.let { settlementAccounts.add(it) }
        calendar.forEach { (key, items) -> if (items.any { it.isSettlement }) settlementAccounts.add(key.first) }
        val unverified = mutableMapOf<String, BigInteger>()
        val known = banks.keys.associateWith { opening.getValue(it).toBigInteger() }.toMutableMap()
        val conservative = known.toMutableMap()
        val missing = mutableSetOf<String>()
        val threshold = thresholdMinor.toBigInteger()
        return buildList {
            for (offset in 0..days) {
                val date = today.plusDays(offset.toLong())
                for (id in banks.keys) {
                    val items = calendar[id to date.toString()].orEmpty()
                    if (items.any { it.amountMinor == null }) missing.add(id)
                    val net = items.fold(BigInteger.ZERO) { total, item -> total + (item.amountMinor ?: 0L).toBigInteger() }
                    val balance = known.getValue(id) + net
                    known[id] = balance
                    // Settlement netting is per bank and date. Do not depend on projected salary or
                    // transfers arriving before a debit, even when the end-of-day estimate is positive.
                    val available = items.fold(conservative.getValue(id)) { start, item ->
                        val amount = item.amountMinor ?: 0L
                        if (amount > 0L && (!item.isSettlement || !item.executed)) start else start + amount.toBigInteger()
                    }
                    conservative[id] = available
                    val todayPosted = if (offset == 0) posted[id].orEmpty() else emptyList()
                    val possible = (unverified[id] ?: BigInteger.ZERO) + items.sumOf { it.possibleCardPaymentMinor.toBigInteger() }
                    unverified[id] = possible
                    add(AccountForecastDay(id, date, balance, available, net, items, id in missing, available < threshold,
                        todayPosted.size, todayPosted.sumOf { Investments.bankChange(it).toBigInteger() },
                        thresholdMinor.takeIf { id in settlementAccounts }, late[id] ?: OverdueExpenses(), possible,
                        openingDay = offset == 0, debitAlreadyPosted = offset == 0 && id in postedDebits))
                }
            }
        }
    }

    internal fun recurring(snapshot: LedgerSnapshot, from: LocalDate, through: LocalDate, banks: Set<String>): List<DueOccurrence> =
        PlanningProjection(snapshot).pending(from, through, banks).filterNot { it.second }.map { it.first }
            .sortedWith(compareBy<DueOccurrence> { it.dueDate }.thenBy { it.rule.id }).toList()

    fun firstShortfall(days: List<AccountForecastDay>): AccountForecastDay? =
        days.asSequence().filter { it.showInDetails && it.knownGapMinor.signum() > 0 }.minByOrNull { it.date }

    /** Includes the opening day. If the same low persists, show when it was first reached. */
    fun minimum(days: List<AccountForecastDay>): AccountForecastDay =
        days.minWith(compareBy<AccountForecastDay> { it.conservativeMinor }.thenBy { it.date })

    fun warning(days: List<AccountForecastDay>): AccountForecastDay? = days.asSequence()
        .filter { it.showInDetails && it.risk > 0 }
        .minWithOrNull(compareByDescending<AccountForecastDay> { it.risk }
            .thenBy { if (it.risk == 2) -it.possibleGapMinor else it.conservativeMinor }.thenBy { it.date })
}
