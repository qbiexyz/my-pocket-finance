package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import kotlin.test.*

class AiEntryTest {
    private val today = LocalDate.of(2026, 11, 6)
    private val snapshot = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH), Account("card", "玉山信用卡", AccountKind.CREDIT), Account("old", "舊帳戶", AccountKind.BANK, archived = true)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("old", "舊", "封存", true)))
    private val proposal = AiEntryProposal("EXPENSE", "120.50", "午餐", "2026-11-05", "MATCHED", "card", "meal", "")
    private fun validate(value: AiEntryProposal) = AiEntry.validate(snapshot, value, today)

    @Test fun exactDraftHasNoTransactionIdentityAndDoesNotMutateTheLedger() {
        val before = snapshot.copy()
        val draft = validate(proposal)
        assertEquals(AiEntryDraft(12050, "午餐", "2026-11-05", "card", "meal", false, false), draft)
        assertEquals(before, snapshot)
        assertTrue(snapshot.transactions.isEmpty())
    }

    @Test fun omittedDateAndAccountUseExplicitDefaultsWhileMissingFieldsStayEmpty() {
        val draft = validate(proposal.copy(date = "", accountStatus = "UNSPECIFIED", accountId = "", amount = "", title = "", categoryId = ""))
        assertEquals("2026-11-06", draft.date); assertTrue(draft.defaultDate)
        assertEquals("card", draft.accountId); assertTrue(draft.defaultAccount)
        assertNull(draft.amountMinor); assertEquals("", draft.title); assertNull(draft.categoryId)
        val empty = AiEntry.validate(LedgerSnapshot(), proposal.copy(date = "", accountStatus = "UNSPECIFIED", accountId = "", categoryId = ""), today)
        assertNull(empty.accountId); assertFalse(empty.defaultAccount)
    }

    @Test fun ambiguousMentionedAccountDoesNotFallBackToPreferredCard() {
        val draft = validate(proposal.copy(accountStatus = "UNRESOLVED", accountId = "", categoryId = ""))
        assertNull(draft.accountId); assertFalse(draft.defaultAccount); assertNull(draft.categoryId)
    }

    @Test fun inventedArchivedAndContradictoryIdsAreRejected() {
        for (id in listOf("missing", "old", "")) assertFailsWith<IllegalArgumentException> { validate(proposal.copy(accountId = id)) }
        for (id in listOf("missing", "old")) assertFailsWith<IllegalArgumentException> { validate(proposal.copy(categoryId = id)) }
        for (status in listOf("UNSPECIFIED", "UNRESOLVED", "unknown")) assertFailsWith<IllegalArgumentException> { validate(proposal.copy(accountStatus = status)) }
    }

    @Test fun nonPositiveRoundedMalformedOrOverflowingAmountsNeverReachTheForm() {
        for (amount in listOf("0", "-10", "12.345", "1e3", "1,200", "100元", " 100 ", "99999999999999999.99"))
            assertFailsWith<IllegalArgumentException>(amount) { validate(proposal.copy(amount = amount)) }
        assertEquals(1L, validate(proposal.copy(amount = "0.01")).amountMinor)
        assertEquals(Long.MAX_VALUE, validate(proposal.copy(amount = "92233720368547758.07")).amountMinor)
    }

    @Test fun invalidDatesUnsupportedTypesClarificationAndUnsafeTitlesAreRejected() {
        for (date in listOf("2026-02-30", "0000-01-01", "26-11-01", "2026-1-1", "明天"))
            assertFailsWith<IllegalArgumentException> { validate(proposal.copy(date = date)) }
        assertEquals("2024-02-29", validate(proposal.copy(date = "2024-02-29")).date)
        for (type in listOf("INCOME", "REFUND", "TRANSFER", "REPAYMENT", "UNSUPPORTED"))
            assertFailsWith<IllegalArgumentException> { validate(proposal.copy(type = type)) }
        assertFailsWith<IllegalArgumentException> { validate(proposal.copy(needsClarification = "請一次描述一筆支出。")) }
        for (title in listOf("長".repeat(201), "一筆\n兩筆")) assertFailsWith<IllegalArgumentException> { validate(proposal.copy(title = title)) }
    }

    @Test fun catalogIncludesOnlyActiveChoicesAndNoFinancialOrHistoricalData() {
        val withPrivateData = snapshot.copy(transactions = listOf(Transaction("PRIVATE_ID", "2026-11-01", TransactionType.EXPENSE, "PRIVATE_TITLE", 123, "cash", categoryId = "meal", note = "PRIVATE_NOTE")))
        val catalog = AiEntry.catalog(withPrivateData).toString()
        assertFalse(catalog.contains("PRIVATE")); assertFalse(catalog.contains("opening"))
        assertFalse(catalog.contains("舊帳戶")); assertFalse(catalog.contains("封存"))
        assertTrue(catalog.contains("玉山信用卡")); assertTrue(catalog.contains("餐飲"))
    }
}
