package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger
import java.time.LocalDate

data class PendingSettlement(val date: String, val netMinor: BigInteger, val balanceAfterMinor: BigInteger)

val InvestmentEvent.awaitingTwdSettlement: Boolean
    get() = us != null && us.settledTwdMinor == null && (kind == InvestmentKind.BUY || kind == InvestmentKind.SELL)

data class UsSettlementConfirmation(val trade: InvestmentEvent, val amountMinor: Long, val cashDate: LocalDate)

fun confirmUsSettlements(snapshot: LedgerSnapshot, confirmations: List<UsSettlementConfirmation>): LedgerSnapshot {
    val byId = confirmations.associateBy { it.trade.id }
    require(byId.isNotEmpty() && byId.size == confirmations.size) { "請確認至少一筆且不重複的美股交割。" }
    val current = snapshot.investments.associateBy { it.id }
    for ((trade, amount, date) in confirmations) {
        require(trade.awaitingTwdSettlement && current[trade.id] == trade) { "有交割紀錄已變更，請重新核對。" }
        require(amount > 0) { "${trade.symbol} 台幣金額必須大於零。" }
        require(date >= LocalDate.parse(trade.date)) { "${trade.symbol} 收付日不能早於成交日。" }
    }
    val updated = snapshot.investments.map { trade ->
        val confirmation = byId[trade.id] ?: return@map trade
        trade.copy(settlementDate = confirmation.cashDate.toString(),
            us = requireNotNull(trade.us).copy(settledTwdMinor = confirmation.amountMinor))
    }
    return snapshot.copy(investments = updated)
}

/** Projects booked purchases and sales against the current account balance, netting only the same cash date. */
fun pendingSettlements(
    events: List<InvestmentEvent>, balances: Map<String, Long>, today: LocalDate
): Map<String, List<PendingSettlement>> {
    val cutoff = today.toString()
    val trades = events.filter {
        it.bankAccountId != null && !it.awaitingTwdSettlement && it.date <= cutoff && it.cashDate > cutoff &&
            (it.kind == InvestmentKind.BUY || it.kind == InvestmentKind.SELL)
    }
    return trades.groupBy { requireNotNull(it.bankAccountId) }.mapValues { (id, accountTrades) ->
        var balance = balances.getValue(id).toBigInteger()
        accountTrades.groupBy { it.cashDate }.toSortedMap().map { (date, fills) ->
            val net = fills.fold(BigInteger.ZERO) { sum, fill -> sum + Investments.settlementMinor(fill).toBigInteger() }
            balance += net
            PendingSettlement(date, net, balance)
        }
    }
}
