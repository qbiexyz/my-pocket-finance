package com.qbiexyz.mypocketfinance.core

import kotlin.test.*
import java.time.YearMonth

class ExpensePaletteTest {
    @Test fun visibleColorsResolveWrapCollisionsRegardlessOfRank() {
        val preferred = mapOf("飲食" to 0, "家用" to 1, "旅遊" to 0)
        val keys = preferred.keys.toList()
        val colors = ExpensePalette.visible(preferred, keys, 3)
        assertEquals(setOf(0, 1, 2), colors.values.toSet())
        assertEquals(1, colors.getValue("家用"))
        assertEquals(colors, ExpensePalette.visible(preferred, keys.reversed(), 3))
    }

    @Test fun categoryColorsSurviveRankChangesAndMissingMonthsIncludingArchivedCategories() {
        val categories = listOf(Category("food", "飲食", "餐飲"), Category("tea", "飲食", "飲料"),
            Category("old", "舊分類", "舊項目", archived = true), Category("ride", "交通", "車資"))
        val snapshot = LedgerSnapshot(accounts = listOf(Account("cash", "現金", AccountKind.CASH)), categories = categories,
            transactions = listOf(
                Transaction("a", "2026-01-01", TransactionType.EXPENSE, "餐飲", 300, "cash", categoryId = "food"),
                Transaction("b", "2026-01-01", TransactionType.EXPENSE, "車資", 100, "cash", categoryId = "ride"),
                Transaction("c", "2026-02-01", TransactionType.EXPENSE, "車資", 400, "cash", categoryId = "ride")))
        val slots = ExpensePalette.slots(categories, size = 6)
        val january = OverviewReports.slices(snapshot, OverviewReports.summary(snapshot, MonthRange(YearMonth.of(2026, 1))))
        val february = OverviewReports.slices(snapshot, OverviewReports.summary(snapshot, MonthRange(YearMonth.of(2026, 2))))
        assertEquals("飲食", january.first().key)
        assertEquals("交通", february.first().key)
        assertEquals(slots[january.last().key], slots[february.first().key])
        assertNotEquals(slots["飲食"], slots["交通"])
        assertEquals(2, slots["交通"])
        assertEquals(mapOf("food" to 0, "tea" to 1), ExpensePalette.slots(categories, "飲食", 6))
        assertTrue(ExpensePalette.slots(categories, "不存在", 6).isEmpty())
    }

    @Test fun palettesWrapWithoutInvalidIndexesAndRejectEmptyPalette() {
        val categories = (0..12).map { Category("id$it", "大分類$it", "小分類") }
        assertTrue(ExpensePalette.slots(categories, size = 6).values.all { it in 0..5 })
        assertFailsWith<IllegalArgumentException> { ExpensePalette.slots(categories, size = 0) }
    }
}
