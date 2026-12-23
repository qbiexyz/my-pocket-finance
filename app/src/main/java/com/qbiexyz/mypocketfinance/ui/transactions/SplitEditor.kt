@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.Ledger
import com.qbiexyz.mypocketfinance.core.TransactionSplit
import java.math.BigDecimal
import java.math.BigInteger
import java.util.UUID

internal data class SplitDraft(
    val id: String = UUID.randomUUID().toString(),
    val amount: String = "",
    val categoryId: String? = null,
    val major: String? = null,
    val title: String = ""
) : java.io.Serializable {
    companion object {
        fun from(part: TransactionSplit, categories: List<Category>) = SplitDraft(
            part.id, Ledger.formatAmount(part.amountMinor), part.categoryId,
            categories.find { it.id == part.categoryId }?.major, part.title
        )
    }
}

internal val SplitDraftSaver = listSaver<List<SplitDraft>, String>(
    save = { parts -> parts.flatMap { listOf(it.id, it.amount, it.categoryId.orEmpty(), it.major.orEmpty(), it.title) } },
    restore = { values -> values.chunked(5).map { SplitDraft(it[0], it[1], it[2].ifEmpty { null }, it[3].ifEmpty { null }, it[4]) } }
)

internal class SplitInputException(val partId: String, message: String) : IllegalArgumentException(message)

internal fun validatedSplit(draft: SplitDraft, index: Int): TransactionSplit {
    val amount = runCatching { Ledger.parseAmount(draft.amount) }.getOrElse { throw SplitInputException(draft.id, "請檢查第 ${index + 1} 筆拆分金額。") }
    if (amount <= 0) throw SplitInputException(draft.id, "第 ${index + 1} 筆拆分金額必須大於 0。")
    val category = draft.categoryId ?: throw SplitInputException(draft.id, "請選擇第 ${index + 1} 筆拆分的大小分類。")
    return TransactionSplit(draft.id, category, amount, draft.title.trim())
}

internal fun validatedSplits(drafts: List<SplitDraft>, total: Long): List<TransactionSplit> {
    require(drafts.size in 2..100) { "拆分需有 2 至 100 筆。" }
    val parts = drafts.mapIndexed { index, draft -> validatedSplit(draft, index) }
    require(parts.fold(BigInteger.ZERO) { sum, part -> sum + BigInteger.valueOf(part.amountMinor) } == BigInteger.valueOf(total)) {
        "拆分合計必須等於整筆金額。請調整金額或使用「填入剩餘金額」。"
    }
    return parts
}

private fun splitMoney(minor: BigInteger) = BigDecimal(minor, 2).stripTrailingZeros().toPlainString()

@Composable
internal fun SplitEditor(
    parts: List<SplitDraft>, totalText: String, categories: List<Category>, busy: Boolean,
    onChange: (List<SplitDraft>) -> Unit, errorPartId: String? = null, validationAttempt: Int = 0,
    summaryPosition: BringIntoViewRequester? = null, recentCategories: List<Category> = emptyList(), errorMessage: String? = null,
    onCreateCategory: ((String) -> Unit)? = null
) {
    var fillError by remember { mutableStateOf<String?>(null) }
    val dismissInput = inputDismissAction()
    val total = runCatching { Ledger.parseAmount(totalText) }.getOrNull()?.takeIf { it > 0 }?.let(BigInteger::valueOf)
    val amounts = parts.map { draft -> if (draft.amount.isBlank()) BigInteger.ZERO else runCatching { Ledger.parseAmount(draft.amount) }.getOrNull()?.takeIf { it >= 0 }?.let(BigInteger::valueOf) }
    val sum = if (amounts.all { it != null }) amounts.filterNotNull().fold(BigInteger.ZERO, BigInteger::add) else null
    val matched = total != null && sum == total && amounts.all { it != null && it > BigInteger.ZERO }
    Card(Modifier.fillMaxWidth().testTag("split-sum").then(summaryPosition?.let { Modifier.bringIntoViewRequester(it) } ?: Modifier), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(when {
                total == null -> "請先輸入整筆金額"
                sum == null -> "請檢查拆分金額格式"
                else -> "已分配 ${splitMoney(sum)} / 總額 ${splitMoney(total)}"
            }, fontWeight = FontWeight.SemiBold, color = if (matched) Mint else Coral)
            if (total != null && sum != null) Text(when {
                sum > total -> "超出 ${splitMoney(sum - total)}"
                sum < total -> "尚差 ${splitMoney(total - sum)}"
                matched -> "金額相符 · ${parts.size} 筆拆分"
                else -> "每筆拆分金額都必須大於 0"
            }, color = if (matched) Mint else Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (errorPartId == null) FieldErrorText(errorMessage, "transaction-form-error")
    parts.forEachIndexed { index, part ->
        key(part.id) {
            var expanded by rememberSaveable {
                mutableStateOf(part.categoryId == null || runCatching { Ledger.parseAmount(part.amount) }.getOrDefault(0) <= 0)
            }
            val headerPosition = remember { BringIntoViewRequester() }
            LaunchedEffect(errorPartId, validationAttempt) {
                if (errorPartId == part.id) {
                    expanded = true
                    withFrameNanos { }
                    headerPosition.bringIntoView()
                }
            }
            fun update(value: SplitDraft) { fillError = null; onChange(parts.map { if (it.id == part.id) value else it }) }
            Card(Modifier.fillMaxWidth().testTag("split-part-$index"), colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth().bringIntoViewRequester(headerPosition), verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).heightIn(min = 48.dp)
                                .testTag("toggle-split-$index")
                                .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
                                .clickable(enabled = !busy, role = Role.Button) { dismissInput(); expanded = !expanded },
                            verticalArrangement = Arrangement.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(part.title.ifBlank { "拆分 ${index + 1}" }, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (expanded) "收合第 ${index + 1} 筆拆分" else "展開第 ${index + 1} 筆拆分")
                            }
                            val category = categories.find { it.id == part.categoryId }
                            val categoryLabel = category?.let { "${it.major} / ${it.minor}" + if (it.archived) "（已封存）" else "" } ?: "未選分類"
                            Text("$categoryLabel · ${part.amount.takeIf { it.isNotBlank() }?.let { "NT$ $it" } ?: "未填金額"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { dismissInput(); onChange(parts.filterNot { it.id == part.id }) }, enabled = !busy && parts.size > 2, modifier = Modifier.testTag("remove-split-$index")) {
                            Icon(Icons.Default.DeleteOutline, "移除第 ${index + 1} 筆拆分")
                        }
                    }
                    if (expanded) {
                        if (errorPartId == part.id) FieldErrorText(errorMessage, "transaction-form-error")
                        OutlinedTextField(part.amount, { update(part.copy(amount = it)) }, Modifier.fillMaxWidth().testTag("split-amount-$index"), label = { Text("第 ${index + 1} 筆金額") }, prefix = { Text("NT$ ") }, singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next))
                        TextButton(onClick = {
                            dismissInput()
                            runCatching {
                                val whole = requireNotNull(total) { "請先輸入正確的整筆金額。" }
                                val other = parts.filterNot { it.id == part.id }.fold(BigInteger.ZERO) { sumOther, draft ->
                                    val minor = if (draft.amount.isBlank()) 0L else Ledger.parseAmount(draft.amount)
                                    require(minor >= 0) { "其他拆分金額不可小於 0。" }
                                    sumOther + BigInteger.valueOf(minor)
                                }
                                val remaining = whole - other
                                require(remaining > BigInteger.ZERO) { "已無剩餘金額，請先調整其他拆分。" }
                                // Positive remaining <= total (a parsed Long), because every other amount is nonnegative.
                                update(part.copy(amount = Ledger.formatAmount(remaining.toLong())))
                            }.onFailure { fillError = it.message ?: "無法填入剩餘金額。" }
                        }, enabled = !busy, modifier = Modifier.testTag("fill-split-$index")) { Text("填入剩餘金額") }
                        CategoryField("第 ${index + 1} 筆分類", part.categoryId, categories, !busy, recentCategories,
                            onCreate = onCreateCategory?.let { create -> { create(part.id) } }) {
                            update(part.copy(categoryId = it.id, major = it.major))
                        }
                        OutlinedTextField(part.title, { update(part.copy(title = it)) }, Modifier.fillMaxWidth().testTag("split-title-$index"), label = { Text("第 ${index + 1} 筆名稱（選填）") }, singleLine = true, enabled = !busy)
                    }
                }
            }
        }
    }
    fillError?.let { Text(it, color = Coral, modifier = Modifier.testTag("split-fill-error")) }
    OutlinedButton(onClick = { dismissInput(); onChange(parts + SplitDraft()) }, enabled = !busy && parts.size < 100, modifier = Modifier.fillMaxWidth().testTag("add-split")) {
        Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("新增拆分")
    }
}
