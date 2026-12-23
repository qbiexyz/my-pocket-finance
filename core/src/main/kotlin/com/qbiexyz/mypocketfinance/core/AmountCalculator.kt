package com.qbiexyz.mypocketfinance.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Decimal arithmetic; normal precedence, no floating point or executable expressions. */
object AmountCalculator {
    fun calculate(expression: String): Long {
        require(expression.length in 1..200) { "請輸入算式（最多 200 個字元）" }
        val text = expression.replace(" ", "").replace('×', '*').replace('÷', '/').replace('−', '-')
        var index = 0
        fun number(): BigDecimal {
            val start = index
            if (index < text.length && text[index] in "+-") index++
            while (index < text.length && (text[index].isDigit() || text[index] == '.')) index++
            return text.substring(start, index).toBigDecimalOrNull() ?: throw IllegalArgumentException("算式尚未完成")
        }
        fun term(): BigDecimal {
            var result = number()
            while (index < text.length && text[index] in "*/") {
                val op = text[index++]; val next = number()
                require(op != '/' || next.signum() != 0) { "不能除以 0" }
                result = if (op == '*') result.multiply(next) else result.divide(next, MathContext.DECIMAL128)
            }
            return result
        }
        var result = term()
        while (index < text.length) {
            val op = text[index++]
            require(op in "+-") { "算式格式不正確" }
            val next = term()
            result = if (op == '+') result.add(next) else result.subtract(next)
        }
        val minor = try { result.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact() }
            catch (_: ArithmeticException) { throw IllegalArgumentException("金額超出可儲存的範圍") }
        require(minor > 0) { "計算結果需大於 0" }
        return minor
    }
}
