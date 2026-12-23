package com.qbiexyz.mypocketfinance.core

import kotlin.test.*

class TransactionSearchTest {
    private val tx = Transaction("expense", "2026-10-31", TransactionType.EXPENSE, "聚餐", 10000, "cash", note = "朋友生日聚餐\n餐廳 ABC")

    @Test fun noteMatchExplainsResultAndSharesFilterCaseAndWhitespaceRules() {
        val snippet = requireNotNull(TransactionSearch.snippet(tx, " abc "))
        assertEquals("備註", snippet.label)
        assertEquals("ABC", snippet.text.substring(snippet.matchStart, snippet.matchEnd))
        assertEquals(listOf(tx), LedgerInsights.filter(LedgerSnapshot(transactions = listOf(tx)), TransactionFilter(query = " abc ")))
        assertNull(TransactionSearch.snippet(tx, ""))
        assertNull(TransactionSearch.snippet(tx, "   "))
        assertNull(TransactionSearch.snippet(tx, "100"))
    }

    @Test fun splitNameShowsOneRelevantSnippetWithoutChangingWholeAmount() {
        val split = tx.copy(note = "", splits = listOf(TransactionSplit("a", "food", 6000, "主餐"), TransactionSplit("b", "food", 4000, "生日蛋糕")))
        val snippet = requireNotNull(TransactionSearch.snippet(split, "蛋糕"))
        assertEquals("拆分項目", snippet.label)
        assertEquals("蛋糕", snippet.text.substring(snippet.matchStart, snippet.matchEnd))
        assertEquals(10000L, LedgerInsights.filter(LedgerSnapshot(transactions = listOf(split)), TransactionFilter(query = "蛋糕")).single().amountMinor)
        assertNull(TransactionSearch.snippet(split, "聚餐"))
    }

    @Test fun longMultilineTextShowsMatchFirstAndPreservesUnicodeAndLongQueries() {
        val long = tx.copy(note = "前文".repeat(100) + "生日\n" + "餐".repeat(56) + "🍰" + "尾文".repeat(100))
        val snippet = requireNotNull(TransactionSearch.snippet(long, "生日"))
        assertTrue(snippet.text.startsWith("…生日 "))
        assertTrue(snippet.text.endsWith("🍰…"))
        assertFalse(snippet.text.contains('\n'))
        val query = "餐".repeat(90)
        val whole = requireNotNull(TransactionSearch.snippet(tx.copy(note = query), query))
        assertEquals(query, whole.text.substring(whole.matchStart, whole.matchEnd))
    }
}
