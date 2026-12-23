package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth

/** The enclosing transaction's TWD amount includes the foreign transaction fee exactly once. */
@Serializable
data class ForeignCardCharge(
    val currency: String,
    val originalMinor: Long,
    val feeBps: Int = 150,
    val referenceRate: String? = null,
    val rateDate: String? = null,
    val confirmed: Boolean = false,
    val statementMonth: String? = null
) : java.io.Serializable {
    fun originalText(): String = BigDecimal.valueOf(originalMinor, 2).stripTrailingZeros().toPlainString()

    fun estimateMinor(): Long? {
        val rate = referenceRate?.toBigDecimalOrNull() ?: return null
        if (rate.signum() <= 0 || rate.scale() !in 0..16 || rate.precision() > 24 || feeBps !in 0..1000) return null
        val converted = BigDecimal.valueOf(originalMinor, 2).multiply(rate)
        val withFee = converted.multiply(BigDecimal.ONE + BigDecimal.valueOf(feeBps.toLong(), 4))
        return runCatching { withFee.setScale(0, RoundingMode.HALF_UP).movePointRight(2).longValueExact() }
            .getOrNull()?.takeIf { it > 0 }
    }

    fun valid(): Boolean =
        currency in listOf("USD", "CNY", "JPY") && originalMinor > 0 &&
            (currency != "JPY" || originalMinor % 100 == 0L) && feeBps in 0..1000 &&
            ((referenceRate == null && rateDate == null) ||
                (referenceRate != null && referenceRate.length <= 35 && estimateMinor() != null &&
                    runCatching { LocalDate.parse(rateDate).year in 1..9999 }.getOrDefault(false))) &&
            (statementMonth == null || runCatching { YearMonth.parse(statementMonth).year in 1..9999 }.getOrDefault(false))
}

data class ForeignExpenseInput(val name: String, val charge: ForeignCardCharge) {
    companion object {
        private val form = Regex("""(.{1,32}?)\s+([0-9]+(?:,[0-9]{3})*(?:\.[0-9]{1,2})?)\s*(USD|美元|美金|JPY|日圓|日元|日幣|CNY|RMB|人民幣)""", RegexOption.IGNORE_CASE)
        fun parse(text: String): ForeignExpenseInput? {
            val match = form.matchEntire(Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)) ?: return null
            val name = match.groupValues[1].trim()
            if (QuickExpense.parse("$name 1") == null) return null
            val minor = runCatching { Ledger.parseAmount(match.groupValues[2].replace(",", "")) }.getOrNull() ?: return null
            val currency = when (match.groupValues[3].uppercase()) {
                "USD", "美元", "美金" -> "USD"
                "JPY", "日圓", "日元", "日幣" -> "JPY"
                else -> "CNY"
            }
            val charge = ForeignCardCharge(currency, minor)
            return if (charge.valid()) ForeignExpenseInput(name, charge) else null
        }
    }
}
