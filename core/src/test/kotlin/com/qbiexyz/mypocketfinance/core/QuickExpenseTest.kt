package com.qbiexyz.mypocketfinance.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QuickExpenseTest {
    @Test fun localTitleAndTwdUseExactCents() {
        assertEquals(QuickExpense("午餐", 12000), QuickExpense.parse(" 午餐 120 "))
        assertEquals(QuickExpense("茶飲", 123450), QuickExpense.parse("茶飲　１，２３４．５０元"))
    }

    @Test fun complexDescriptionsAndInvalidAmountsStayForReview() {
        listOf("昨天午餐 120", "晚餐 120 玉山信用卡", "午餐 3.999", "午餐 0", "午餐 -10", "午餐 1,20",
            "收入 123", "日幣 50", "還款 300", "午餐 92233720368547759").forEach { assertNull(QuickExpense.parse(it), it) }
    }
}
