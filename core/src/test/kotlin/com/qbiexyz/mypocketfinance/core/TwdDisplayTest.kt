package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TwdDisplayTest {
    @Test fun wholeDollarRoundingIsSymmetricAndNeverShowsNegativeZero() {
        assertEquals("1,234", TwdDisplay.amount(123_449L))
        assertEquals("1,235", TwdDisplay.amount(123_450L))
        assertEquals("-1,235", TwdDisplay.amount(-123_450L))
        assertEquals("0", TwdDisplay.amount(-49L))
        assertEquals("92,233,720,368,547,758", TwdDisplay.amount(Long.MAX_VALUE))
        assertEquals("-92,233,720,368,547,758", TwdDisplay.amount(Long.MIN_VALUE))
        assertEquals("100,000,000,000,000,001", TwdDisplay.amount(BigInteger("10000000000000000050")))
    }

    @Test fun dailyAveragesRoundOnlyAfterDivision() {
        assertEquals("10", TwdDisplay.average(2_099L, 2))
        assertEquals("11", TwdDisplay.average(2_100L, 2))
        assertEquals("-11", TwdDisplay.average(-2_100L, 2))
        assertEquals("92,233,720,368,547,758", TwdDisplay.average(Long.MAX_VALUE.toBigInteger() * 4.toBigInteger(), 4))
        assertFailsWith<IllegalArgumentException> { TwdDisplay.average(0L, 0) }
    }

    @Test fun differencesDoNotAppearSettledWhenShortByLessThanOneDollar() {
        assertEquals("不到 1 元", TwdDisplay.shortfall(49.toBigInteger()))
        assertEquals("NT$ 1", TwdDisplay.shortfall((-100).toBigInteger()))
        assertEquals("NT$ 0", TwdDisplay.difference(BigInteger.ZERO))
        assertEquals("多不到 1 元", TwdDisplay.difference(BigInteger.ONE))
        assertEquals("少不到 1 元", TwdDisplay.difference((-99).toBigInteger()))
        assertEquals("NT$ -1", TwdDisplay.difference((-100).toBigInteger()))
    }

    @Test fun editableAmountsRoundTripAndCanonicalStringsStayExact() {
        assertEquals("123", Ledger.inputAmount(12_300L))
        assertEquals("123.00", Ledger.formatAmount(12_300L))
        assertEquals("123.50", Ledger.inputAmount(12_350L))
        for (n in listOf(Long.MIN_VALUE, -1L, 0L, 12_300L, 12_356L, Long.MAX_VALUE)) {
            assertEquals(n, Ledger.parseAmount(Ledger.inputAmount(n)))
        }
    }
}
