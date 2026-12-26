package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import androidx.core.content.edit
import com.qbiexyz.mypocketfinance.core.Account
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.Transaction
import com.qbiexyz.mypocketfinance.core.TransactionType
import java.util.Locale

/** A favorite has no fields for splits, foreign charges or refund links. */
internal fun canSaveTemplate(tx: Transaction): Boolean =
    (tx.type == TransactionType.EXPENSE || tx.type == TransactionType.INCOME) &&
        tx.splits.isEmpty() && tx.currency == "TWD" && tx.foreignCard == null && tx.refundedTransactionId == null

/** A manually selected category and a manually selected account have independent priority. */
internal data class EntryDefaults(
    val category: String?,
    val categoryFromName: Boolean,
    val account: String?
)

internal fun resolveEntryDefaults(
    current: EntryDefaults, rememberedCategory: String?, suggestedAccount: String?, keepAccount: Boolean
): EntryDefaults {
    val fillCategory = current.categoryFromName || current.category == null
    return EntryDefaults(
        category = if (fillCategory) rememberedCategory else current.category,
        categoryFromName = fillCategory && rememberedCategory != null,
        account = if (keepAccount) current.account else suggestedAccount
    )
}

/** Resolve IDs against the current ledger each time, including after a restore or account archival. */
internal class EntryTitleRules(context: Context) {
    private val categories = context.getSharedPreferences("entry_title_categories", Context.MODE_PRIVATE)
    private val accounts = context.getSharedPreferences("entry_title_accounts", Context.MODE_PRIVATE)
    fun key(name: String) = name.trim().lowercase(Locale.ROOT)
    fun titles(): List<String> = (categories.all.keys + accounts.all.keys).sorted()

    /**
     * A null choice leaves the existing setting untouched. Snapshot values here so the callback
     * can run after the editor has closed, and only after the ledger write has succeeded.
     */
    fun afterSave(tx: Transaction, categoryChange: Boolean?, accountChange: Boolean?): (() -> Unit)? {
        if (tx.type != TransactionType.EXPENSE || tx.splits.isNotEmpty() || tx.title.isBlank()) return null
        val name = key(tx.title)
        val category = tx.categoryId
        val account = tx.fromAccountId
        val changeCategory = category != null && categoryChange != null
        val changeAccount = account != null && accountChange != null && tx.foreignCard == null
        if (!changeCategory && !changeAccount) return null
        return {
            if (changeCategory) rememberCategory(name, category.takeIf { categoryChange == true })
            if (changeAccount) rememberAccount(name, account.takeIf { accountChange == true })
        }
    }

    fun category(name: String, options: List<Category>): String? =
        categories.getString(key(name), null)?.takeIf { id -> options.any { !it.archived && it.id == id } }

    // An explicit rule pointing to an archived account requires another choice. Never fall through
    // to the default card, even if the new selection would otherwise be a valid expense.
    fun account(name: String, options: List<Account>, fallback: String? = null): String? =
        accounts.getString(key(name), fallback)?.takeIf { id -> options.any { !it.archived && it.id == id } }

    fun rememberCategory(name: String, id: String?) = categories.edit { putString(key(name), id) }
    fun rememberAccount(name: String, id: String?) = accounts.edit { putString(key(name), id) }
}
