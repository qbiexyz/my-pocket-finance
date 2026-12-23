package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class TransactionCopiesTest {
    private val date = LocalDate.of(2026, 10, 20)
    private val original = Transaction("old", "2025-01-01", TransactionType.EXPENSE, "午餐", 12_300, "card", categoryId = "meal", note = "備註",
        createdAt = "2025-01-01T00:00:00Z", updatedAt = "2025-01-02T00:00:00Z", source = mapOf("row" to "12"))

    @Test fun draftKeepsEditableFieldsButGetsANewIdentityDateAndNoImportMetadata() {
        val draft = TransactionCopies.draft(original, date)
        assertNotEquals(original.id, draft.id); assertEquals(date.toString(), draft.date)
        assertEquals(original.copy(id = draft.id, date = draft.date, createdAt = draft.createdAt, updatedAt = draft.updatedAt, source = emptyMap()), draft)
        assertNotEquals(original.createdAt, draft.createdAt)
        assertEquals("old", original.id); assertEquals("2025-01-01", original.date)
        assertEquals(mapOf("row" to "12"), original.source)
    }

    @Test fun splitPartsGetNewIdsWithoutChangingAmountsCategoriesTitlesOrOrder() {
        val split = original.copy(categoryId = null, splits = listOf(TransactionSplit("a", "meal", 10_000, "主餐"), TransactionSplit("b", "drink", 2_300, "飲料")))
        val draft = TransactionCopies.draft(split, date)
        assertEquals(split.amountMinor, draft.splits.sumOf { it.amountMinor })
        assertEquals(split.splits.map { Triple(it.categoryId, it.amountMinor, it.title) }, draft.splits.map { Triple(it.categoryId, it.amountMinor, it.title) })
        assertTrue(draft.splits.none { part -> split.splits.any { it.id == part.id } })
        assertEquals(2, draft.splits.map { it.id }.distinct().size)
    }

    @Test fun incomeTransfersAndRepaymentsKeepTheirTypeAndBothEndpoints() {
        TransactionType.entries.filterNot { it == TransactionType.REFUND }.forEach { type ->
            val row = original.copy(type = type, fromAccountId = if (type == TransactionType.INCOME) null else "bank", toAccountId = if (type == TransactionType.EXPENSE) null else "other", categoryId = if (type == TransactionType.EXPENSE) "meal" else null)
            val draft = TransactionCopies.draft(row, date)
            assertEquals(type, draft.type); assertEquals(row.fromAccountId, draft.fromAccountId); assertEquals(row.toAccountId, draft.toAccountId)
        }
    }

    @Test fun repeatedCopiesHaveIndependentIdentitiesAndUnsupportedDatesAreRejected() {
        assertNotEquals(TransactionCopies.draft(original, date).id, TransactionCopies.draft(original, date).id)
        assertFailsWith<IllegalArgumentException> { TransactionCopies.draft(original, LocalDate.of(0, 1, 1)) }
    }
}
