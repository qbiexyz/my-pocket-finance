package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.qbiexyz.mypocketfinance.ai.*
import com.qbiexyz.mypocketfinance.core.*

@Composable
internal fun AiEntryFlow(snapshot: LedgerSnapshot, ai: AiViewModel, onClose: () -> Unit, onApply: (AiEntryDraft) -> Unit) {
    val preferred = rememberExpenseAccount(snapshot)
    val state by ai.state.collectAsState()
    var settings by rememberSaveable { mutableStateOf(false) }
    var description by rememberSaveable { mutableStateOf("") }
    DisposableEffect(ai) { onDispose { ai.reset() } }
    LaunchedEffect(state.entryDraft) {
        state.entryDraft?.let { onApply(if (it.defaultAccount && preferred != null) it.copy(accountId = preferred) else it) }
    }
    val simple = remember(description) { QuickExpense.parse(description) }
    val foreign = remember(description) { ForeignExpenseInput.parse(description) }
    if (settings) AiSettingsSheet(state, { ai.cancel(); settings = false }, ai::save, ai::test, ai::clear)
    else AiEntrySheet(state, description, simple != null || foreign != null, foreign != null, {
        description = it
        ai.reset()
    }, onClose, { ai.reset(); settings = true }, {
        if (foreign != null) {
            val cards = snapshot.accounts.filter { !it.archived && it.kind == AccountKind.CREDIT }
            val account = cards.find { it.id == snapshot.planning.cardSetup?.cardId } ?: LedgerInsights.defaultExpenseAccount(cards)
            onApply(AiEntryDraft(null, foreign.name, today().toString(), account?.id, null,
                defaultDate = true, defaultAccount = account != null, foreignCard = foreign.charge))
        } else if (simple != null) {
            val account = snapshot.accounts.firstOrNull { it.id == preferred }
            onApply(AiEntryDraft(simple.amountMinor, simple.title, today().toString(), account?.id, null,
                defaultDate = true, defaultAccount = account != null))
        } else ai.draft(snapshot, description, today())
    })
}

@Composable
private fun AiEntrySheet(state: AiUiState, description: String, local: Boolean, foreign: Boolean, onDescription: (String) -> Unit,
    onClose: () -> Unit, onSettings: () -> Unit, onGenerate: () -> Unit) {
    EditorSheet("一句話記帳", onClose) {
        val dismissInput = inputDismissAction()
        OutlinedTextField(description, { if (it.length <= 500) onDescription(it) },
            Modifier.fillMaxWidth().testTag("ai-entry-description"), label = { Text("描述這筆支出") },
            placeholder = { Text("昨天午餐 120，信用卡") }, minLines = 2, maxLines = 4, enabled = !state.busy)
        Text(if (foreign) "本機辨識 · 外幣刷卡" else if (local) "本機辨識 · 新台幣支出" else "輸入「午餐 120」可離線填入。較完整的描述可交給 AI，只傳這次文字與可用帳戶、分類名稱。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (!state.configured && !local) {
            Button(onClick = { dismissInput(); onSettings() }, Modifier.testTag("ai-entry-settings")) { Text("設定 OpenAI API key") }
        } else Button(onClick = { dismissInput(); onGenerate() }, enabled = !state.busy && description.isNotBlank(),
            modifier = Modifier.fillMaxWidth().testTag("ai-entry-generate")) { Text(if (state.busy) "處理中…" else if (foreign) "填入外幣刷卡" else if (local) "離線填入" else "AI 填入") }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.message?.let { Text(it, Modifier.testTag("ai-entry-message"), color = Muted) }
    }
}
