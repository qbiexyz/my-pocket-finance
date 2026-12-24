package com.qbiexyz.mypocketfinance.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.Transaction

/** Resolve sensitive text at display time, including when privacy changes mid-snackbar. */
internal data class EntryReceipt(val entry: Transaction) : SnackbarVisuals {
    override val message = "已記帳"
    override val actionLabel = "修改"
    override val duration = SnackbarDuration.Short
    override val withDismissAction = true
}

internal fun savedLabel(tx: Transaction, snapshot: LedgerSnapshot, hidden: Boolean): String {
    if (hidden) return "已記帳"
    val account = snapshot.accounts.find { it.id == (tx.fromAccountId ?: tx.toAccountId) }
    val label = tx.title.take(14).replace('\n', ' ')
    return "已記帳　$label NT$ ${money(tx.amountMinor)}" + (account?.let { " · ${it.name.take(14)}" } ?: "")
}

@Composable
internal fun FinanceMessage(data: SnackbarData, snapshot: LedgerSnapshot) {
    val receipt = data.visuals as? EntryReceipt
    if (receipt == null) Snackbar(data)
    else {
        val text = savedLabel(receipt.entry, snapshot, LocalAmountsHidden.current)
        Snackbar(object : SnackbarData by data {
            override val visuals = object : SnackbarVisuals by receipt {
                override val message = text
            }
        })
    }
}
