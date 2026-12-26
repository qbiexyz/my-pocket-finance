package com.qbiexyz.mypocketfinance.core

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/** Presentation only. Transactions, matching and settlement comparisons stay in minor units. */
object TwdDisplay {
    fun amount(minor: Long): String = whole(BigDecimal.valueOf(minor, 2))
    fun amount(minor: BigInteger): String = whole(BigDecimal(minor, 2))

    /** Divide directly to dollars. Rounding to cents first can move 10.495 up to 11. */
    fun average(minor: Long, days: Int): String = average(minor.toBigInteger(), days)
    fun average(minor: BigInteger, days: Int): String {
        require(days > 0)
        return grouped(BigDecimal(minor, 2).divide(days.toBigDecimal(), 0, RoundingMode.HALF_UP))
    }

    fun shortfall(minor: BigInteger): String =
        if (minor.signum() != 0 && minor.abs() < BigInteger.valueOf(100)) "不到 1 元"
        else "NT$ " + amount(minor.abs())

    fun difference(minor: BigInteger): String = when {
        minor.signum() != 0 && minor.abs() < BigInteger.valueOf(100) ->
            (if (minor.signum() > 0) "多" else "少") + shortfall(minor)
        else -> "NT$ " + amount(minor)
    }

    private fun whole(value: BigDecimal) = grouped(value.setScale(0, RoundingMode.HALF_UP))
    private fun grouped(value: BigDecimal) = NumberFormat.getIntegerInstance(Locale.TAIWAN).format(value)
}
