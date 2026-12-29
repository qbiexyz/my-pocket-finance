package com.qbiexyz.mypocketfinance.core

import kotlin.test.*

class RecentCategoriesTest {
    private val categories = listOf(Category("a", "飲食", "餐飲"), Category("b", "飲食", "飲料"), Category("c", "交通", "公車"), Category("d", "購物", "用品"), Category("old", "舊", "封存", true))
    private fun tx(id: String, category: String, saved: String) = Transaction(id, "2026-10-01", TransactionType.EXPENSE, id, 100, "cash", categoryId = category, createdAt = saved, updatedAt = saved)
    private fun ids(snapshot: LedgerSnapshot) = RecentCategories.forEntry(snapshot).map { it.id }

    @Test fun lastSavedOrEditedExpensesProvideThreeDistinctShortcutsWithoutReorderingLedger() {
        val rows = listOf(tx("1", "a", "2026-10-01T00:00:00Z"), tx("2", "b", "2026-10-02T00:00:00Z"), tx("3", "c", "2026-10-03T00:00:00Z"), tx("4", "d", "2026-10-04T00:00:00Z"), tx("5", "d", "2026-10-05T00:00:00Z"))
        val snapshot = LedgerSnapshot(categories = categories, transactions = rows)
        assertEquals(listOf("d", "c", "b"), ids(snapshot))
        assertEquals(listOf("a", "d", "c"), ids(snapshot.copy(transactions = rows.map { if (it.id == "1") it.copy(updatedAt = "2026-10-06T00:00:00Z") else it })))
        assertEquals(rows, snapshot.transactions); assertEquals(categories, snapshot.categories)
    }

    @Test fun splitsContributeInSavedOrderAndDoNotDuplicateSingleCategories() {
        val split = tx("split", "", "2026-10-05T00:00:00Z").copy(categoryId = null, splits = listOf(TransactionSplit("1", "b", 30), TransactionSplit("2", "a", 30), TransactionSplit("3", "b", 40)))
        assertEquals(listOf("b", "a", "c"), ids(LedgerSnapshot(categories = categories, transactions = listOf(split, tx("other", "c", "2026-10-01T00:00:00Z")))))
    }

    @Test fun archivedMissingTrashFavoritesAndNonExpensesNeverBecomeShortcuts() {
        val newest = "2026-10-10T00:00:00Z"
        val snapshot = LedgerSnapshot(categories = categories, transactions = listOf(tx("old", "old", newest), tx("missing", "missing", newest), tx("income", "a", newest).copy(type = TransactionType.INCOME), tx("valid", "c", "2026-10-01T00:00:00Z")),
            trash = listOf(DeletedTransaction(tx("deleted", "b", newest), newest)), favorites = listOf(Favorite("fav", "a", categoryId = "a")))
        assertEquals(listOf("c"), ids(snapshot))
        assertTrue(ids(LedgerSnapshot(categories = categories)).isEmpty())
    }

    @Test fun timestampsAreComparedAsInstantsAndInvalidLegacyValuesFallBackSafely() {
        val snapshot = LedgerSnapshot(categories = categories, transactions = listOf(tx("a", "a", "2026-10-02T01:00:00+08:00"), tx("b", "b", "2026-10-01T20:00:00Z"), tx("c", "c", "2026-10-01T00:00:00Z").copy(updatedAt = ""), tx("d", "d", "")))
        assertEquals(listOf("b", "a", "c"), ids(snapshot))
    }

    @Test fun exactTitleMatchesComeFirstThenRecentCategoriesFillTheSameThreeSlots() {
        val snapshot = LedgerSnapshot(categories = categories, transactions = listOf(
            tx("new", "c", "2026-10-06T00:00:00Z"), tx("second", "d", "2026-10-05T00:00:00Z"),
            tx("older", "b", "2026-10-01T00:00:00Z").copy(title = "飲料"), tx("oldest", "a", "2026-09-01T00:00:00Z").copy(title = "飲料")
        ))
        assertEquals(listOf("b", "a", "c"), RecentCategories.forEntry(snapshot, " 飲料 ").map { it.id })
        assertEquals(listOf("c", "d", "b"), RecentCategories.forEntry(snapshot, "飲").map { it.id })
        assertEquals(ids(snapshot), RecentCategories.forEntry(snapshot, "   ").map { it.id })
    }

    @Test fun splitNamesMatchTheirOwnCategoryAndParentNameMatchesTheWholeSplit() {
        val split = tx("購物", "", "2026-09-01T00:00:00Z").copy(categoryId = null, splits = listOf(
            TransactionSplit("part-1", "a", 40, "餐點"), TransactionSplit("part-2", "b", 60, "Coffee")))
        val snapshot = LedgerSnapshot(categories = categories, transactions = listOf(split, tx("最近", "c", "2026-10-01T00:00:00Z")))
        assertEquals(listOf("b", "c", "a"), RecentCategories.forEntry(snapshot, "coffee").map { it.id })
        assertEquals(listOf("a", "b", "c"), RecentCategories.forEntry(snapshot, "購物").map { it.id })
    }

    @Test fun titleMatchCannotPromoteArchivedDeletedOrNonExpenseCategories() {
        val matching = tx("飲料", "a", "2026-10-01T00:00:00Z")
        val snapshot = LedgerSnapshot(categories = categories, transactions = listOf(
            matching.copy(id = "archived", categoryId = "old"), matching.copy(id = "missing", categoryId = "missing"),
            matching.copy(id = "income", type = TransactionType.INCOME), tx("其他", "c", "2026-10-02T00:00:00Z")),
            trash = listOf(DeletedTransaction(matching, "2026-10-03T00:00:00Z")))
        assertEquals(listOf("c"), RecentCategories.forEntry(snapshot, "飲料").map { it.id })
    }

    @Test fun oneIndexServesRepeatedTitleQueriesAndPaymentShortcutsAcrossArchivedReferences() {
        val rows = listOf("a", "b", "c", "d", "old").mapIndexed { i, category ->
            tx(i.toString(), category, "2026-10-0${i + 1}T00:00:00Z").copy(
                title = if (i == 0 || i == 1) "Coffee" else "其他",
                fromAccountId = if (i == 4) "closed" else if (i == 0) "bank" else "cash")
        }
        val snapshot = LedgerSnapshot(categories = categories, transactions = rows, accounts = listOf(
            Account("cash", "現金", AccountKind.CASH), Account("bank", "銀行", AccountKind.BANK),
            Account("closed", "舊帳戶", AccountKind.BANK, archived = true)))
        val index = RecentCategories.index(snapshot)
        assertEquals(listOf("cash", "bank"), index.paymentAccounts.map { it.id })
        assertEquals(listOf("b", "a", "d"), index.forTitle("  COFFEE ").map { it.id })
        assertEquals(listOf("d", "c", "b"), index.forTitle("coff").map { it.id })
        assertEquals(index.forTitle("coffee"), index.forTitle("Coffee"))
        val updated = RecentCategories.index(snapshot.copy(transactions = rows.drop(1)))
        assertEquals(listOf("b", "d", "c"), updated.forTitle("coffee").map { it.id })
        assertEquals(listOf("cash"), updated.paymentAccounts.map { it.id })
    }
}
