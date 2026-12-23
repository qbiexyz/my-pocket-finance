package com.qbiexyz.mypocketfinance.ui

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.YearMonth

class CardStatementFlowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun partialPaymentBeforeDeadlineIsSuggestedAndOnlyRemainderIsPosted() {
        val setup = CardBillingSetup("card", "bank", 15, 25)
        val bill = CardStatements.template(setup, YearMonth.from(today()).minusMonths(1)).copy(actualMinor = 1_000_000L)
        val partial = Transaction("manual", "${bill.month}-18", TransactionType.REPAYMENT, "手動繳款", 200_000L, "bank", "card")
        var ledger by mutableStateOf(LedgerSnapshot(accounts = listOf(Account("card", "信用卡", AccountKind.CREDIT),
            Account("bank", "銀行", AccountKind.BANK, 1_000_000L)), transactions = listOf(partial),
            planning = PlanningData(cardSetup = setup, cardBills = listOf(bill))))
        compose.setContent {
            PocketFinanceTheme {
                CardStatementSheet(ledger, "card", false, null, {}, {}, { _, _ -> }, { stored, review ->
                    ledger = CardStatements.confirm(ledger, stored, review)
                })
            }
        }
        compose.onNodeWithText("可能已繳 NT$ 2,000（待核對）").performScrollTo().assertExists()
        compose.onNodeWithText("依目前配對，預計尚需 NT$ 8,000").assertExists()
        compose.onNodeWithTag("bill-confirm").performScrollTo().performClick()
        compose.onNodeWithTag("bill-confirm-final").performClick()
        compose.runOnIdle {
            assertEquals(listOf(200_000L, 800_000L), ledger.transactions.map { it.amountMinor })
            assertTrue(ledger.planning.cardBills.single().confirmed)
        }
    }

    @Test fun setupThenCheckBankBillAndConfirmOnlyOutstandingBalance() {
        val setup = CardBillingSetup("card", "bank", 15, 25)
        val now = today()
        val lastClosed = YearMonth.from(now).minusMonths(if (now.dayOfMonth < 15) 1 else 0)
        val month = lastClosed.minusMonths(1)
        val bill = CardStatements.template(setup, month).copy(actualMinor = 10_000)
        val manual = Transaction("manual", bill.dueDate, TransactionType.REPAYMENT, "已繳部分", 3_000, "bank", "card")
        var snapshot by mutableStateOf(LedgerSnapshot(accounts = listOf(
            Account("card", "測試信用卡", AccountKind.CREDIT), Account("bank", "測試銀行", AccountKind.BANK, 8_000)
        ), transactions = listOf(manual)))
        var open by mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme {
                if (!open) AccountsScreen(snapshot, {}, {}, {}, onCardStatement = { open = true })
                else CardStatementSheet(snapshot, "card", false, null, { open = false },
                    { snapshot = CardStatements.saveSetup(snapshot, it) },
                    { next, old -> snapshot = CardStatements.saveBill(snapshot, next, old) },
                    { saved, review ->
                        snapshot = CardStatements.confirm(snapshot, saved, review)
                        snapshot = CardStatements.confirm(snapshot, saved, review)
                    })
            }
        }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-statement-card"))
        compose.onNodeWithTag("account-statement-card").performClick()
        compose.onNodeWithTag("bill-close-day").performScrollTo().performTextReplacement("15")
        compose.onNodeWithTag("bill-debit-day").performScrollTo().performTextReplacement("25")
        compose.onNodeWithTag("bill-save-settings").performScrollTo().performClick()
        compose.onNodeWithContentDescription("上一個月").performScrollTo().performClick()
        compose.onNodeWithTag("bill-actual").performScrollTo().performTextReplacement("100")
        compose.onNodeWithTag("bill-save").performScrollTo().performClick()
        compose.onNodeWithText("尚差 NT$ 20").performScrollTo().assertExists()
        compose.captureValidation("card-statement")
        compose.onNodeWithTag("bill-confirm").performScrollTo().performClick()
        compose.onNodeWithTag("bill-confirm-final").performClick()
        compose.onNodeWithText("已確認 · 帳單應繳 NT$ 100").performScrollTo().assertExists()
        compose.runOnIdle {
            assertEquals(listOf(3_000L, 7_000L), snapshot.transactions.map { it.amountMinor })
            assertEquals(setup, snapshot.planning.cardSetup)
            assertEquals(bill.month, snapshot.planning.cardBills.single().month)
            open = false
        }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-statement-card"))
        compose.onNodeWithTag("account-statement-card").performClick()
        compose.onNodeWithContentDescription("上一個月").performScrollTo().performClick()
        compose.onNodeWithText("已確認 · 帳單應繳 NT$ 100").assertExists()
        compose.onNodeWithTag("bill-confirm").assertDoesNotExist()
    }
}
