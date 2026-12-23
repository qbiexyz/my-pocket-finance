package com.qbiexyz.mypocketfinance.core

import java.text.Normalizer

/** Conservative offline shortcut. Dates, currencies, accounts and compound descriptions use the detailed form. */
data class QuickExpense(val title: String, val amountMinor: Long) {
    companion object {
        private val shortForm = Regex("""([^\s,，。＋+、;；]{1,32})[\s　]+([^\s　]+)""")
        private val money = Regex("""(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\.[0-9]{1,2})?元?""")
        private val qualified = Regex("""昨天|昨日|今天|今日|前天|明天|上週|上周|上月|美[元金]|日[元圓幣]|外幣|歐元|港幣|收入|退款|轉帳|還款|繳卡費|股息|買股|賣股|刷卡|信用卡|現金|USD|JPY|EUR""", RegexOption.IGNORE_CASE)
        fun parse(input: String): QuickExpense? {
            val match = shortForm.matchEntire(input.trim()) ?: return null
            val title = match.groupValues[1]
            if (title.none(Char::isLetter) || title.any(Char::isISOControl) || qualified.containsMatchIn(title)) return null
            val value = Normalizer.normalize(match.groupValues[2], Normalizer.Form.NFKC)
            if (!money.matches(value)) return null
            val minor = runCatching { Ledger.parseAmount(value.removeSuffix("元").replace(",", "")) }.getOrNull() ?: return null
            return if (minor > 0) QuickExpense(title, minor) else null
        }
    }
}
