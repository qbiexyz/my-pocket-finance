package com.qbiexyz.mypocketfinance.core

import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate

/** A single bank line. Trades share a cash date, but a dividend or an unknown amount never nets. */
@ConsistentCopyVisibility
data class BankCashLine internal constructor(
    val events: List<InvestmentEvent>,
    val netMinor: BigInteger?,
    val hasPendingTrades: Boolean = false
) {
    val grouped get() = events.size > 1
    val lastId get() = events.last().id
    val date get() = events.first().cashDate

    /** Match the bank figure or a specific fill. Never manufacture a subtotal from the hits. */
    fun match(query: String, amount: TransactionAmount?): BankCashMatch? {
        val needle = query.trim()
        if (needle.isEmpty() && amount == null) return BankCashMatch(this, events)
        fun accepts(value: BigInteger?): Boolean = when {
            amount == null -> true
            value == null -> false
            value.abs().bitLength() > 63 -> amount.mode in setOf(AmountMode.GT, AmountMode.GTE)
            else -> amount.accepts(value.abs().toLong())
        }
        fun matches(value: BigInteger?, description: String): Boolean = accepts(value) && (
            needle.isEmpty() || date.contains(needle) || description.contains(needle, ignoreCase = true) ||
                value != null && LedgerInsights.matchesMoney(BigDecimal(value, 2), needle)
            )
        val label = when (netMinor?.signum()) {
            -1 -> "交割淨扣款"
            1 -> "交割淨收款"
            else -> "交割淨額"
        }
        if (grouped && matches(netMinor, label)) return BankCashMatch(this, events)
        val matching = events.filter { event ->
            val value = if (grouped) Investments.bankChange(event).toBigInteger() else netMinor
            matches(value, "${event.symbol} ${event.name} ${event.bankLabel} ${event.date}")
        }
        return if (matching.isEmpty()) null else BankCashMatch(this, matching, onlyDetails = grouped)
    }
}

data class BankCashMatch(val line: BankCashLine, val details: List<InvestmentEvent>, val onlyDetails: Boolean = false)

val InvestmentEvent.bankLabel: String get() = when (kind) {
    InvestmentKind.DEPOSIT -> "券商入金"
    InvestmentKind.WITHDRAW -> "券商出金"
    InvestmentKind.BUY -> "買進交割"
    InvestmentKind.SELL -> "賣出交割"
    InvestmentKind.DIVIDEND -> "股息入帳"
    InvestmentKind.QUOTE -> "估值"
}

data class AccountNetChange(val knownMinor: BigInteger, val pendingCount: Int)

/** One index per account, prepared before applying any search or amount conditions. */
object AccountActivity {
    fun bankLines(investments: List<InvestmentEvent>, accountId: String): List<BankCashLine> {
        val byDay = investments.asSequence().filter { it.bankAccountId == accountId && it.kind != InvestmentKind.QUOTE }
            .groupBy { it.cashDate }.toSortedMap()
        return buildList {
            for (events in byDay.values) {
                val (trades, other) = events.partition {
                    !it.awaitingTwdSettlement && (it.kind == InvestmentKind.BUY || it.kind == InvestmentKind.SELL)
                }
                if (trades.isNotEmpty()) add(BankCashLine(trades, trades.sumOf { Investments.bankChange(it).toBigInteger() },
                    hasPendingTrades = other.any { it.awaitingTwdSettlement }))
                other.forEach { event ->
                    val value = if (event.awaitingTwdSettlement) null else Investments.bankChange(event).toBigInteger()
                    add(BankCashLine(listOf(event), value))
                }
            }
        }
    }

    /** Account change is independent of text, amount, category and type filters. Future cash is never posted. */
    fun postedChange(snapshot: LedgerSnapshot, account: Account, today: LocalDate, from: String?, through: String?): AccountNetChange {
        val end = minOf(through ?: today.toString(), today.toString())
        fun contains(date: String) = (from == null || date >= from) && date <= end
        var known = snapshot.transactions.asSequence().filter {
            (it.fromAccountId == account.id || it.toAccountId == account.id) && contains(it.date)
        }.sumOf { AccountLedger.change(account, it).toBigInteger() }
        var pending = 0
        for (event in snapshot.investments) {
            if (event.bankAccountId != account.id || !contains(event.cashDate)) continue
            if (event.awaitingTwdSettlement) pending++ else known += Investments.bankChange(event).toBigInteger()
        }
        return AccountNetChange(known, pending)
    }
}
