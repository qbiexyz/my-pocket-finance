package com.qbiexyz.mypocketfinance.core
import kotlin.test.*

class AmountCalculatorTest {
    @Test fun `normal precedence and decimal calculations are exact`() {
        assertEquals(1_400L, AmountCalculator.calculate("2+3×4"))
        assertEquals(30L, AmountCalculator.calculate("0.1+0.2"))
        assertEquals(200L, AmountCalculator.calculate("8÷2−2"))
        assertEquals(33L, AmountCalculator.calculate("1÷3"))
        assertEquals(101L, AmountCalculator.calculate("2.01÷2"))
    }
    @Test fun `invalid zero negative unfinished overflow and excessive input cannot become an amount`() {
        listOf("", "1÷0", "1+", "3−4", "0", "1.2.3", "1a2", "999999999999999999999", "1".repeat(201)).forEach {
            assertFailsWith<IllegalArgumentException>(it) { AmountCalculator.calculate(it) }
        }
    }
}
