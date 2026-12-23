package com.qbiexyz.mypocketfinance.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

/** Open the period control that stays outside the transaction filter panel. */
internal fun ComposeTestRule.chooseTransactionPeriod(option: String) {
    onNodeWithTag("transactions-list").performScrollToNode(hasTestTag("transaction-period-row"))
    onNode(hasTestTag("choose-month") or hasTestTag("transactions-all-period") or hasTestTag("transactions-period")).performClick()
    onNodeWithTag("period-option-$option").performClick()
}
