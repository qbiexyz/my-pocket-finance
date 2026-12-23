@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.investment.SettlementCalendarStore
import com.qbiexyz.mypocketfinance.market.TaiwanMarketData
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

@Composable
internal fun InvestmentEditor(
    snapshot: LedgerSnapshot, original: InvestmentEvent?, selected: InvestmentPosition?, initialKind: InvestmentKind,
    busy: Boolean, feedback: String?, onClose: () -> Unit, onSave: (InvestmentEvent) -> Unit, onDelete: (String) -> Unit,
    initialAccountId: String? = null, thresholdMinor: Long = CashForecast.DEFAULT_THRESHOLD_MINOR
) {
    val id = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by rememberSaveable { mutableStateOf(false) }
    var pendingSave by rememberSaveable { mutableStateOf<String?>(null) }
    val persisted = snapshot.investments.find { it.id == id }
    LaunchedEffect(persisted, pendingSave, pendingDelete) {
        if (pendingDelete && persisted == null) onClose()
        else if (pendingSave != null && persisted == LedgerJson.format.decodeFromString<InvestmentEvent>(pendingSave!!)) onClose()
    }
    var us by rememberSaveable { mutableStateOf(original?.let { it.us != null } ?: (selected?.us != null)) }
    val switchMarket: (() -> Unit)? = if (original == null && selected == null) ({ us = !us }) else null
    val submit: (InvestmentEvent) -> Unit = { event ->
        if (event == persisted) onClose()
        else {
            pendingSave = LedgerJson.format.encodeToString(event)
            onSave(event)
        }
    }
    key(us) {
        if (us) UsInvestmentEditor(snapshot, id, original, selected, initialKind, initialAccountId,
            busy, feedback, switchMarket, onClose, submit, { confirmDelete = true }, thresholdMinor = thresholdMinor)
        else TaiwanInvestmentEditor(snapshot, id, original, selected, initialKind, initialAccountId,
            busy, feedback, switchMarket, onClose, submit, { confirmDelete = true }, thresholdMinor)
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("刪除這筆投資紀錄？") },
        text = { Text("${original?.date.orEmpty()}　${original?.kind?.uiName().orEmpty()} ${original?.symbol.orEmpty()}。刪除後會重新計算持股、損益與相關帳戶餘額。") },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false; pendingDelete = true; onDelete(id)
        }, enabled = !busy, modifier = Modifier.testTag("investment-confirm-delete")) { Text("刪除", color = Coral) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
}

@Composable
private fun TaiwanInvestmentEditor(
    snapshot: LedgerSnapshot, id: String, original: InvestmentEvent?, selected: InvestmentPosition?,
    initialKind: InvestmentKind, initialAccountId: String?, busy: Boolean, feedback: String?,
    switchMarket: (() -> Unit)?, onClose: () -> Unit, onSave: (InvestmentEvent) -> Unit, onDelete: () -> Unit,
    thresholdMinor: Long
) {
    val firstDate = rememberSaveable { original?.date ?: today().toString() }
    val firstSymbol = rememberSaveable { original?.symbol ?: selected?.symbol.orEmpty() }
    val firstName = rememberSaveable { original?.name ?: selected?.name?.takeUnless { it == firstSymbol }.orEmpty() }
    var date by rememberSaveable { mutableStateOf(firstDate) }
    var kind by rememberSaveable { mutableStateOf(original?.kind ?: initialKind) }
    var symbol by rememberSaveable { mutableStateOf(firstSymbol) }
    val normalized = symbol.trim().uppercase(Locale.ROOT)
    var editedName by rememberSaveable(normalized) { mutableStateOf<String?>(null) }
    val storedName = remember(snapshot.investments, normalized) {
        snapshot.investments.asReversed().firstOrNull { it.symbol == normalized && it.name.isNotBlank() && it.name != normalized }?.name
    }
    val knownName = when {
        normalized == firstSymbol && (original != null || firstName.isNotBlank()) -> firstName
        else -> storedName ?: TaiwanMarketData.offlineName(normalized)
    }
    var fetchedName by rememberSaveable(normalized) { mutableStateOf<String?>(null) }
    val name = editedName ?: knownName ?: fetchedName.orEmpty()
    var shares by rememberSaveable { mutableStateOf(original?.shares?.takeIf { it > 0 }?.toString().orEmpty()) }
    var price by rememberSaveable { mutableStateOf(inputAmount(original?.priceMinor)) }
    var amount by rememberSaveable { mutableStateOf(inputAmount(original?.amountMinor)) }
    var fee by rememberSaveable { mutableStateOf(inputAmount(original?.feeMinor)) }
    var tax by rememberSaveable { mutableStateOf(inputAmount(original?.taxMinor)) }
    // A null selection means the user has not chosen a settlement method. An empty ID denotes broker cash.
    val automaticId = rememberAutomaticSettlementAccount(snapshot)
    val preferred = rememberSettlementAccount(snapshot)
    val defaultTradeAccount = if (initialAccountId == null) preferred else initialAccountId.takeIf { id ->
        id.isEmpty() || snapshot.accounts.any { it.id == id && it.kind == AccountKind.BANK && !it.archived }
    }
    val firstSettlement = if (original != null) original.takeUnless { it.kind == InvestmentKind.QUOTE }?.let { it.bankAccountId.orEmpty() }
        else defaultTradeAccount.takeIf { initialKind == InvestmentKind.BUY || initialKind == InvestmentKind.SELL }
    var settlement by rememberSaveable { mutableStateOf<String?>(firstSettlement) }
    var choseSettlement by rememberSaveable { mutableStateOf(false) }
    val firstCashDate = original?.takeIf { it.bankAccountId != null && it.kind in listOf(InvestmentKind.BUY, InvestmentKind.SELL) }?.cashDate.orEmpty()
    var cashDate by rememberSaveable { mutableStateOf(firstCashDate) }
    var automatic by rememberSaveable { mutableStateOf(original?.autoSettlement ?: true) }
    var keepSavedEstimate by rememberSaveable { mutableStateOf(original?.autoSettlement == true) }
    var pickingDate by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val trade = kind == InvestmentKind.BUY || kind == InvestmentKind.SELL
    val transfer = kind == InvestmentKind.DEPOSIT || kind == InvestmentKind.WITHDRAW
    val quote = kind == InvestmentKind.QUOTE
    LaunchedEffect(normalized, transfer, editedName, knownName) {
        if (!transfer && normalized.isNotEmpty() && editedName == null && knownName == null && fetchedName == null) {
            delay(450)
            fetchedName = withContext(Dispatchers.IO) {
                try { TaiwanMarketData().lookupName(normalized) } catch (_: IOException) { null }
            }
        }
    }
    val separateCashDate = trade && !settlement.isNullOrEmpty()
    val bankOptions = snapshot.accounts.filter { it.kind == AccountKind.BANK && (!it.archived || it.id == original?.bankAccountId) }
    val automaticAccountTrade = separateCashDate && settlement == automaticId
    // A renamed or archived account can still contain an earlier automatic settlement.
    val savedAutoTrade = separateCashDate && original?.autoSettlement == true && settlement == original.bankAccountId
    val supportsAuto = automaticAccountTrade || savedAutoTrade
    val usingAuto = supportsAuto && automatic
    val suggestion = if (usingAuto && !keepSavedEstimate) suggestedSettlement(date) else null
    val dateLabel = when {
        !usingAuto -> "交割日"
        suggestion?.review == true && suggestion.date != null -> "預計交割日 · 待核對"
        else -> "預計交割日 · T+2"
    }
    val effectiveDate = when {
        !separateCashDate -> date
        usingAuto && keepSavedEstimate -> firstCashDate
        usingAuto -> suggestion?.date
        else -> cashDate.trim()
    }
    fun selectSettlement(account: String?) {
        if (settlement == account) return
        settlement = account
        val sameAsSaved = original != null && firstSettlement == account
        cashDate = if (sameAsSaved) firstCashDate else ""
        automatic = !sameAsSaved || original?.autoSettlement == true
        keepSavedEstimate = sameAsSaved && automatic && date == firstDate
    }
    fun manualDate(value: String) {
        cashDate = value
        automatic = false
        keepSavedEstimate = false
        error = null
    }
    val wholeDollarGross = trade && (original?.wholeDollarGross ?: automaticAccountTrade)
    val settlementOptions = (if (transfer) emptyList() else listOf("")) + bankOptions.map { it.id }
    val dirty = kind != (original?.kind ?: initialKind) || date != firstDate ||
        symbol != firstSymbol || (editedName != null && editedName != firstName) || shares != original?.shares?.takeIf { it > 0 }?.toString().orEmpty() ||
        price != inputAmount(original?.priceMinor) || amount != inputAmount(original?.amountMinor) ||
        fee != inputAmount(original?.feeMinor) || tax != inputAmount(original?.taxMinor) ||
        settlement != firstSettlement || (separateCashDate && when {
            original != null -> effectiveDate.orEmpty().ifBlank { date } != firstCashDate || usingAuto != original.autoSettlement
            else -> !usingAuto && cashDate.isNotBlank()
        })
    val close = rememberFormClose(dirty, busy, onClose)
    fun assemble(validateDate: Boolean = true): InvestmentEvent {
        if (!transfer) require(normalized.isNotEmpty()) { "請填寫證券代號。" }
        if (!quote) require(settlement != null && settlement in settlementOptions) {
            if (transfer) "請選擇資金轉入或轉出的銀行帳戶。" else "請選擇交割帳戶。"
        }
        val quantity = if (trade) shares.trim().toLongOrNull()?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("股數請填大於零的整數，零股也以股計。") else 0
        val settlementDay = effectiveDate?.takeIf { separateCashDate && it.isNotEmpty() &&
            (it != date || usingAuto || original?.settlementDate == it) }
        if (validateDate && supportsAuto) require(!effectiveDate.isNullOrEmpty()) { "請依券商明細手動指定交割日。" }
        if (validateDate && settlementDay != null) {
            val valid = runCatching { LocalDate.parse(settlementDay) }.getOrNull()
            require(valid != null && valid.toString() == settlementDay) { "交割日請填寫 yyyy-MM-dd，例如 2026-11-25。" }
            require(!valid.isBefore(LocalDate.parse(date))) { "交割日不能早於成交日。" }
        }
        return InvestmentEvent(id = id, date = date, kind = kind, symbol = if (transfer) "" else normalized,
            name = if (transfer) "" else name.trim(), shares = quantity,
            priceMinor = if (trade || quote) readInvestmentAmount(price, "每股價格") else 0L,
            amountMinor = if (transfer || kind == InvestmentKind.DIVIDEND) readInvestmentAmount(amount, "金額") else 0L,
            feeMinor = if (trade) readInvestmentAmount(fee, "手續費", optional = true) else 0L,
            taxMinor = if (trade) readInvestmentAmount(tax, "交易稅", optional = true) else 0L,
            bankAccountId = settlement?.takeIf { !quote && it.isNotEmpty() }, settlementDate = settlementDay,
            wholeDollarGross = wholeDollarGross, autoSettlement = usingAuto && settlementDay != null)
    }
    val save = save@{
        val candidate = try { assemble() } catch (e: IllegalArgumentException) { error = e.message; return@save }
        error = null
        onSave(candidate)
    }
    val purchase = if (kind == InvestmentKind.BUY) runCatching { assemble(validateDate = false) }.getOrNull() else null
    val debit = purchase?.let { runCatching { Math.negateExact(Investments.settlementMinor(it)) }.getOrNull() }
    EditorSheet(if (original == null) "新增投資紀錄" else "編輯投資紀錄", close, closeEnabled = !busy,
        footer = {
            if (purchase != null && debit != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                AdaptivePair(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), first = { slot ->
                    Column(slot) {
                        AmountText("應扣 NT$ ${moneyFormatter()(debit)}", Modifier.testTag("investment-debit"), style = MaterialTheme.typography.titleMedium)
                        Text("含成交費稅", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }, second = { slot ->
                    if (separateCashDate) {
                        val dismiss = inputDismissAction()
                        TextButton(onClick = { dismiss(); pickingDate = "cash" }, enabled = !busy,
                            modifier = slot.testTag("investment-effective-date")) {
                            Column {
                                Text(dateLabel, style = MaterialTheme.typography.labelSmall)
                                Text(effectiveDate.orEmpty().ifBlank { if (supportsAuto) "請手動指定" else date })
                            }
                            Icon(Icons.Default.CalendarToday, "修改交割日", Modifier.padding(start = 8.dp).size(18.dp))
                        }
                    } else Text("交割日 ${purchase.cashDate}", slot.testTag("investment-effective-date"),
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                })
            }
            FormFooter(busy, error, feedback, "儲存紀錄", "investment-save", save)
        }) {
        if (switchMarket != null) InvestmentMarketPicker(false, dirty, busy, switchMarket)
        ChoiceField("紀錄類型", kind, InvestmentKind.entries.toList(), { it.uiName() }, {
            kind = it
            if (original == null && !choseSettlement) selectSettlement(
                if (it == InvestmentKind.BUY || it == InvestmentKind.SELL) defaultTradeAccount else null)
            error = null
        }, enabled = !busy)
        if (!transfer) {
            PlanningTextField(symbol, { symbol = it; error = null }, "證券代號", "investment-symbol", busy)
            PlanningTextField(name, { editedName = it; error = null }, "名稱（選填）", "investment-name", busy)
        }
        if (trade) PlanningTextField(shares, { shares = it; error = null }, "成交股數（股）", "investment-shares", busy, amount = true)
        if (quote || trade) PlanningTextField(price, { price = it; error = null },
            if (quote) "每股估值（元）" else "成交單價（元）", "investment-price", busy, amount = true)
        if (wholeDollarGross) Text("同一委託同價合併填寫，價金取整元。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (kind == InvestmentKind.DIVIDEND || transfer) PlanningTextField(amount, { amount = it; error = null },
            if (kind == InvestmentKind.DIVIDEND) "實收股息（已扣費稅）" else "轉移金額（元）", "investment-amount", busy, amount = true)
        if (!quote) {
            val accountLabel = when (kind) {
                InvestmentKind.DEPOSIT -> "由哪個銀行轉入券商"
                InvestmentKind.WITHDRAW -> "由券商轉入哪個銀行"
                InvestmentKind.DIVIDEND -> "股息入帳帳戶"
                else -> "交割帳戶"
            }
            ChoiceField(accountLabel, settlement?.takeIf { it in settlementOptions }, settlementOptions, { accountId ->
                if (accountId.isEmpty()) "券商現金" else bankOptions.first { it.id == accountId }.name
            }, { selectSettlement(it); choseSettlement = true; error = null }, enabled = !busy)
            if (transfer && bankOptions.isEmpty()) Text("請先在帳戶頁建立銀行帳戶。", color = Muted,
                style = MaterialTheme.typography.bodySmall)
        }
        if (trade) {
            ExpandableDetails("成交費稅", "investment-fees") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlanningTextField(fee, { fee = it; error = null }, "手續費（元）", "investment-fee", busy, amount = true)
                    PlanningTextField(tax, { tax = it; error = null }, "交易稅（元）", "investment-tax", busy, amount = true)
                }
            }
        }
        val dismissInput = inputDismissAction()
        val eventDateLabel = when {
            quote -> "估值日期"
            trade -> "成交日期"
            else -> "收付日期"
        }
        OutlinedButton(onClick = { dismissInput(); pickingDate = "trade" }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("investment-date")) {
            Icon(Icons.Default.CalendarToday, null)
            Text("$eventDateLabel　$date", Modifier.padding(start = 8.dp))
        }
        if (separateCashDate) ExpandableDetails(
            dateLabel + "　" +
                effectiveDate.orEmpty().ifBlank { if (supportsAuto) "請手動指定" else "同成交日" },
            "investment-settlement-options") {
            OutlinedTextField(value = effectiveDate.orEmpty(), onValueChange = ::manualDate,
                modifier = Modifier.fillMaxWidth().testTag("investment-settlement-date"), enabled = !busy, singleLine = true,
                label = { Text("交割日（yyyy-MM-dd）") }, supportingText = {
                    Text(when {
                        usingAuto && effectiveDate == null -> "行事曆無可用日期，請依券商明細指定。"
                        suggestion?.review == true -> "行事曆待更新，請核對券商明細。"
                        supportsAuto -> "依券商明細可手動調整。"
                        else -> "留白表示與成交日相同。"
                    })
                },
                trailingIcon = {
                    IconButton(onClick = { dismissInput(); pickingDate = "cash" }, enabled = !busy) {
                        Icon(Icons.Default.CalendarToday, "選擇交割日")
                    }
                })
            if (supportsAuto && !usingAuto) TextButton(onClick = {
                dismissInput(); automatic = true; keepSavedEstimate = false; error = null
            }, enabled = !busy, modifier = Modifier.testTag("investment-auto-settlement")) { Text("恢復自動 T+2") }
        }
        if (separateCashDate) TradeCashPreview(snapshot, runCatching { assemble() }.getOrNull(), thresholdMinor)
        if (original != null) TextButton(onClick = { dismissInput(); onDelete() }, enabled = !busy,
            modifier = Modifier.testTag("investment-delete")) { Text("刪除這筆紀錄", color = Coral) }
    }
    if (pickingDate != null) {
        val initial = if (pickingDate == "cash") effectiveDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } else null
        InvestmentDatePicker(initial ?: LocalDate.parse(date), { pickingDate = null }) { selectedDay ->
            val selectedDate = selectedDay.toString()
            if (pickingDate == "cash") manualDate(selectedDate)
            else if (selectedDate != date) { date = selectedDate; keepSavedEstimate = false }
            pickingDate = null
            error = null
        }
    }

}

@Composable
internal fun InvestmentDatePicker(initial: LocalDate, onCancel: () -> Unit, onDate: (LocalDate) -> Unit) {
    val start = initial.takeIf { it.year in DatePickerDefaults.YearRange } ?: today()
    val picker = rememberDatePickerState(initialSelectedDateMillis = start.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(onDismissRequest = onCancel, confirmButton = {
        TextButton(onClick = { picker.selectedDateMillis?.let { onDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } },
            enabled = picker.selectedDateMillis != null) { Text("確認") }
    }, dismissButton = { TextButton(onClick = onCancel) { Text("取消") } }) { DatePicker(picker) }
}

private data class CalendarSuggestion(val date: String?, val review: Boolean)

@Composable
private fun suggestedSettlement(tradeDate: String): CalendarSuggestion {
    val context = LocalContext.current.applicationContext
    val calendar = remember(context) { SettlementCalendarStore(context) }
    val day = remember(tradeDate) { LocalDate.parse(tradeDate) }
    fun read() = CalendarSuggestion(calendar.estimate(day)?.toString(), calendar.needsReview(day))
    var suggestion by remember(calendar, day) { mutableStateOf(read()) }
    LaunchedEffect(calendar, day) {
        calendar.refresh(day)
        suggestion = read()
    }
    return suggestion
}

internal fun inputAmount(minor: Long?) = minor?.takeIf { it != 0L }?.let(Ledger::formatAmount).orEmpty()

internal fun readInvestmentAmount(text: String, label: String, optional: Boolean = false): Long {
    if (optional && text.isBlank()) return 0L
    val amount = try { Ledger.parseAmount(text) } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("$label：${e.message}")
    }
    require(if (optional) amount >= 0 else amount > 0) { "$label 必須${if (optional) "大於或等於零" else "大於零"}。" }
    return amount
}
