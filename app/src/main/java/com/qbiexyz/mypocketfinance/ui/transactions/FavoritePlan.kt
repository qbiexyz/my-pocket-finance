package com.qbiexyz.mypocketfinance.ui

import com.qbiexyz.mypocketfinance.core.Account
import com.qbiexyz.mypocketfinance.core.AccountKind
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.Favorite
import com.qbiexyz.mypocketfinance.core.Ledger
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.TransactionType

/** One result drives the picker, confirmation and applied values. No write or fallback account here. */
internal data class FavoritePlan(
    val item: Favorite,
    val amount: String,
    val from: Account?,
    val to: Account?,
    val category: Category?,
    val keepAmount: Boolean,
    val keepFrom: Boolean,
    val keepTo: Boolean,
    val keepCategory: Boolean
) {
    fun summary(format: (Long) -> String): String {
        fun choice(label: String?, kept: Boolean, missing: String) =
            if (label == null) missing else if (kept) "保留 $label" else label
        val money = when {
            keepAmount -> retainedAmount(amount, format)
            item.amountMinor != null -> "${format(requireNotNull(item.amountMinor))} 元"
            else -> "每次輸入金額"
        }
        val source = choice(from?.name, keepFrom, "待選付款帳戶")
        val target = choice(to?.name, keepTo, if (item.type == TransactionType.REPAYMENT) "待選信用卡" else "待選收款帳戶")
        val fields = when (item.type) {
            TransactionType.EXPENSE -> choice(category?.let(::categoryName), keepCategory, "待選分類") + " · " + source
            TransactionType.INCOME -> target
            else -> "$source → $target"
        }
        return "${typeLabel(item.type)} · $money · $fields"
    }
}

internal fun retainedAmount(raw: String, format: (Long) -> String): String =
    runCatching { Ledger.parseAmount(raw) }.getOrNull()?.takeIf { it > 0 }?.let { "沿用 ${format(it)} 元" }
        ?: "沿用輸入，請檢查金額"

internal fun planFavorite(
    item: Favorite, snapshot: LedgerSnapshot, type: TransactionType, form: ExpenseForm, destination: String?
): FavoritePlan {
    val same = item.type == type
    val keepAmount = same && form.amountEntered && form.amount.isNotBlank() && form.foreign == null && !form.split
    val keepCategory = same && type == TransactionType.EXPENSE && !form.split && form.categoryChosen
    val keepFrom = same && type != TransactionType.INCOME && form.accountChosen
    val keepTo = same && type != TransactionType.EXPENSE && form.destinationChosen
    fun account(id: String?) = snapshot.accounts.find { it.id == id && !it.archived }
    val from = account(if (keepFrom) form.from else item.fromAccountId)?.takeIf {
        item.type != TransactionType.INCOME && (item.type == TransactionType.EXPENSE || it.kind != AccountKind.CREDIT)
    }
    val to = account(if (keepTo) destination else item.toAccountId)?.takeIf {
        item.type != TransactionType.EXPENSE && (it.kind == AccountKind.CREDIT) == (item.type == TransactionType.REPAYMENT)
    }
    // A template's payer can conflict with the selected destination (and vice versa).
    // Leave the unselected side blank so the user can resolve it before saving.
    val collision = from != null && from.id == to?.id
    val categoryId = if (keepCategory) form.category else item.categoryId
    val category = snapshot.categories.find { item.type == TransactionType.EXPENSE && !it.archived && it.id == categoryId }
    return FavoritePlan(
        item, if (keepAmount) form.amount else item.amountMinor?.let(Ledger::inputAmount).orEmpty(),
        from.takeUnless { collision && keepTo && !keepFrom }, to.takeUnless { collision && (!keepTo || keepFrom) },
        category, keepAmount, keepFrom, keepTo, keepCategory
    )
}
