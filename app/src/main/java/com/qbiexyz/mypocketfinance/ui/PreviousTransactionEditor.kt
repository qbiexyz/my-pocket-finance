package com.qbiexyz.mypocketfinance.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.qbiexyz.mypocketfinance.core.LedgerJson
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.Transaction
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/** Keep the next draft mounted while correcting the last saved entry. */
@Composable
internal fun PreviousTransactionEditor(
    id: String, snapshot: LedgerSnapshot, busy: Boolean, message: String?,
    close: () -> Unit, onSave: (Transaction, Transaction) -> Unit, onSaved: (Transaction) -> Unit
) {
    val current = snapshot.transactions.firstOrNull { it.id == id }
    if (current == null) {
        LaunchedEffect(id) { close() }
        return
    }
    val initial by rememberSaveable(id) { mutableStateOf(LedgerJson.format.encodeToString(current)) }
    val original = remember(initial) { LedgerJson.format.decodeFromString<Transaction>(initial) }
    var pending by rememberSaveable(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(current, pending) {
        if (pending != null && pending == LedgerJson.format.encodeToString(current)) onSaved(current)
    }
    TransactionEditor(
        snapshot = snapshot, original = original, favorite = null, favoriteOnly = false,
        autoKeyboard = false, busy = busy, feedback = message, onClose = close,
        onSave = { changed, _ ->
            if (changed == original && current == original) close()
            else {
                pending = LedgerJson.format.encodeToString(changed)
                onSave(original, changed)
            }
        },
        onSaveFavorite = {}, onDelete = {}, nestedEdit = true
    )
}
