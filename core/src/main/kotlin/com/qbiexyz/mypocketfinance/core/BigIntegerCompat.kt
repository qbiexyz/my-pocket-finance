package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger

/** Equivalent to longValueExact, which is only available starting with Android API 31. */
internal fun BigInteger.toLongExactCompat(): Long {
    if (bitLength() > 63) throw ArithmeticException("金額超出 Long 範圍")
    return toLong()
}
