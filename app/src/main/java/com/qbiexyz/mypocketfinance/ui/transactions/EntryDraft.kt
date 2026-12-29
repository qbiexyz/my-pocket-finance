package com.qbiexyz.mypocketfinance.ui

import com.qbiexyz.mypocketfinance.core.ForeignCardCharge
import com.qbiexyz.mypocketfinance.core.Ledger
import com.qbiexyz.mypocketfinance.core.TransactionType
import java.time.LocalDate

/** Immutable form values. A template omits the date and may omit account, amount and category. */
internal data class EntryDraft(
    val type: TransactionType, val amount: String, val title: String, val date: String?,
    val from: String?, val to: String?, val category: String?, val note: String,
    val split: Boolean, val parts: List<SplitDraft>, val makeFavorite: Boolean
) {
    private val template get() = date == null

    /** Ignore formatting and the major-category browsing state when deciding whether to ask before closing. */
    fun normalized() = copy(
        amount = canonicalAmount(amount), title = title.trim(), note = note.trim(),
        parts = if (split) parts.map { it.copy(amount = canonicalAmount(it.amount), title = it.title.trim(), major = null) }
            else emptyList()
    )

    fun checkedAmount(): Long? {
        val minor = if (template && amount.isBlank()) null else Ledger.parseAmount(amount)
        require(minor == null || minor > 0) { "金額必須大於 0。" }
        return minor
    }

    /** Field numbers index the corresponding BringIntoViewRequester in the editor. */
    fun checkField(field: Int, hasDestination: Boolean, partId: String? = null) {
        when (field) {
            0 -> checkedAmount()
            1 -> require(title.isNotBlank()) { "請輸入項目名稱。" }
            2 -> if (type == TransactionType.EXPENSE) {
                if (split) {
                    if (partId == null) validatedSplits(parts, requireNotNull(checkedAmount()))
                    else parts.indexOfFirst { it.id == partId }.takeIf { it >= 0 }?.let { validatedSplit(parts[it], it) }
                } else if (!template) require(category != null) { "請選擇分類，也可在此新增。" }
            }
            3 -> if (!template) {
                if (type != TransactionType.INCOME) require(from != null) { "請選擇付款帳戶，也可在此新增。" }
                if (type != TransactionType.EXPENSE) require(to != null) {
                    when {
                        type != TransactionType.REPAYMENT -> "請選擇收款帳戶。"
                        !hasDestination -> "請先建立信用卡帳戶。"
                        else -> "請選擇還款信用卡。"
                    }
                }
            }
            5 -> require(runCatching { LocalDate.parse(date).year in 1..9999 }.getOrDefault(false)) { "請選擇有效日期。" }
        }
    }
}

/** Full reversible state for the AI draft preview, including the user's explicit choices. */
internal data class ExpenseForm(
    val amount: String, val title: String, val date: String, val from: String?, val category: String?,
    val note: String, val expandedNote: Boolean, val split: Boolean, val parts: List<SplitDraft>,
    val favorite: Boolean, val requireAccount: Boolean, val categoryFromName: Boolean,
    val foreign: ForeignCardCharge?, val requestRate: Boolean, val accountChosen: Boolean, val amountEntered: Boolean,
    val categoryChosen: Boolean = false, val destinationChosen: Boolean = false
) : java.io.Serializable

/** Only the current form can be saved. Alternate types live for the lifetime of this editor. */
internal data class TypeDraft(val form: ExpenseForm, val destination: String?) : java.io.Serializable

/** Pending preferences apply only to the expense title and target that the user checked. */
internal data class PendingTitleRule(val name: String, val target: String, val enabled: Boolean) : java.io.Serializable {
    fun choiceFor(title: String, id: String?): Boolean? = enabled.takeIf { name == title && target == id }
}
