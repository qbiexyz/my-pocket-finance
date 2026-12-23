package com.qbiexyz.mypocketfinance.core

data class SearchSnippet(val label: String, val text: String, val matchStart: Int, val matchEnd: Int)

/** Explains an otherwise invisible match without changing filtering or financial totals. */
object TransactionSearch {
    fun snippet(transaction: Transaction, query: String): SearchSnippet? {
        val needle = query.trim()
        if (needle.isEmpty()) return null
        val fields = listOf("備註" to transaction.note) + transaction.splits.map { "拆分項目" to it.title }
        for ((label, value) in fields) {
            val start = value.indexOf(needle, ignoreCase = true)
            if (start < 0) continue
            var end = (start + maxOf(needle.length, 60)).coerceAtMost(value.length)
            if (end < value.length && value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) end++
            val prefix = if (start > 0) "…" else ""
            val text = prefix + value.substring(start, end).map { if (it.isWhitespace()) ' ' else it }.joinToString("") + if (end < value.length) "…" else ""
            return SearchSnippet(label, text, prefix.length, prefix.length + needle.length)
        }
        return null
    }
}
