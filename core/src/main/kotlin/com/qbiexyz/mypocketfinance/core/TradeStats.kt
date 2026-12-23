package com.qbiexyz.mypocketfinance.core

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/** Prices in trading currency units, per-share cost in TWD, return in percentage points. */
data class TradeStats(
    val avgPrice: BigDecimal? = null,
    val avgCostTwd: BigDecimal? = null,
    val boughtShares: BigInteger = BigInteger.ZERO,
    val soldShares: BigInteger = BigInteger.ZERO,
    val avgBuyPrice: BigDecimal? = null,
    val avgSellPrice: BigDecimal? = null,
    val returnPercent: BigDecimal? = null
)

/** Quantity and price history never supply actual cash amounts or change the ledger's cost allocation. */
internal class TradeAccumulator {
    private class Fills {
        var quantity: BigInteger = BigInteger.ZERO
        private var gross = BigInteger.ZERO
        fun append(fill: InvestmentEvent): BigDecimal {
            val units = fill.shares.toBigInteger()
            val value = units * fill.priceMinor.toBigInteger()
            quantity += units
            gross += value
            return value.toBigDecimal()
        }

        fun average() = if (quantity.signum() == 0) null else
            gross.toBigDecimal().movePointLeft(2).divide(quantity.toBigDecimal(), 4, RoundingMode.HALF_UP)
    }

    private val buys = Fills()
    private val sales = Fills()
    private var priceMinor = BigDecimal.ZERO

    fun buy(fill: InvestmentEvent, held: Long) {
        val prior = priceMinor * held.toBigDecimal()
        val gross = buys.append(fill)
        priceMinor = (prior + gross).divide(held.toBigDecimal() + fill.shares.toBigDecimal(), MathContext.DECIMAL128)
    }

    fun sell(fill: InvestmentEvent, held: Long) {
        sales.append(fill)
        // Partial sales leave the moving price unchanged. Reopening starts a fresh position.
        if (fill.shares == held) priceMinor = BigDecimal.ZERO
    }

    fun summary(held: Long, costMinor: Long?, unrealizedMinor: Long?) = TradeStats(
        avgPrice = if (held == 0L) null else priceMinor.movePointLeft(2).setScale(4, RoundingMode.HALF_UP),
        avgCostTwd = if (held == 0L) null else costMinor?.toBigDecimal()?.movePointLeft(2)
            ?.divide(held.toBigDecimal(), 4, RoundingMode.HALF_UP),
        boughtShares = buys.quantity, soldShares = sales.quantity,
        avgBuyPrice = buys.average(), avgSellPrice = sales.average(),
        returnPercent = if (held > 0L && costMinor != null && costMinor > 0L && unrealizedMinor != null)
            unrealizedMinor.toBigDecimal().movePointRight(2).divide(costMinor.toBigDecimal(), 2, RoundingMode.HALF_UP)
        else null
    )
}
