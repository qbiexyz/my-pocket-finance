package com.qbiexyz.mypocketfinance.core

enum class AmountMode(val label: String) {
    ANY("不限"), EQ("等於"), GT("超過"), GTE("以上"), LT("低於"), LTE("以下"), BETWEEN("區間")
}

/** Bounds always refer to the full TWD transaction, including when category totals use a split. */
@ConsistentCopyVisibility
data class TransactionAmount private constructor(val mode: AmountMode, val first: Long, val last: Long) : java.io.Serializable {
    fun accepts(amount: Long): Boolean = when (mode) {
        AmountMode.ANY -> true
        AmountMode.EQ -> amount == first
        AmountMode.GT -> amount > first
        AmountMode.GTE -> amount >= first
        AmountMode.LT -> amount < first
        AmountMode.LTE -> amount <= first
        AmountMode.BETWEEN -> amount in first..last
    }

    fun label(format: (Long) -> String): String = when (mode) {
        AmountMode.ANY -> "不限金額"
        AmountMode.BETWEEN -> "${format(first)}～${format(last)} 元"
        AmountMode.GTE, AmountMode.LTE -> "${format(first)} 元${mode.label}"
        else -> "${mode.label} ${format(first)} 元"
    }

    companion object {
        fun parse(mode: AmountMode, first: String, last: String): TransactionAmount? {
            if (mode == AmountMode.ANY) {
                require(first.isEmpty() && last.isEmpty()) { "不限金額時不可指定數字。" }
                return null
            }
            fun bound(value: String): Long {
                require(value.trim().length in 1..24) { "請填寫有效金額。" }
                return Ledger.parseAmount(value).also { require(it >= 0) { "金額不可為負數。" } }
            }
            val low = bound(first)
            val high = if (mode == AmountMode.BETWEEN) bound(last) else low
            require(mode == AmountMode.BETWEEN || last.isEmpty()) { "單一金額條件不能指定第二個數字。" }
            require(low <= high) { "起始金額不可大於結束金額。" }
            return TransactionAmount(mode, low, high)
        }
    }
}
