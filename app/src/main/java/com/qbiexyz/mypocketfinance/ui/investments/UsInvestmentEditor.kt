package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.qbiexyz.mypocketfinance.market.UsSettlementCalendar
import com.qbiexyz.mypocketfinance.market.UsSecurityDirectory
import java.io.File
import java.io.IOException
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun InvestmentMarketPicker(us: Boolean, dirty: Boolean, busy: Boolean, onSwitch: () -> Unit) {
    val change = rememberFormClose(dirty, busy, onSwitch)
    val dismiss = inputDismissAction()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(false, true).forEach { option ->
            FilterChip(selected = us == option, onClick = { if (us != option) { dismiss(); change() } },
                enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .testTag(if (option) "investment-market-us" else "investment-market-tw"),
                label = { Text(if (option) "美股複委託" else "台股") })
        }
    }
}

@Composable
internal fun UsInvestmentEditor(
    snapshot: LedgerSnapshot, id: String, original: InvestmentEvent?, selected: InvestmentPosition?,
    initialKind: InvestmentKind, initialAccountId: String?, busy: Boolean, feedback: String?,
    switchMarket: (() -> Unit)?, onClose: () -> Unit, onSave: (InvestmentEvent) -> Unit, onDelete: () -> Unit,
    refreshNames: (File) -> Map<String, String> = UsSecurityDirectory.Companion::refresh,
    thresholdMinor: Long = CashForecast.DEFAULT_THRESHOLD_MINOR
) {
    val kinds = listOf(InvestmentKind.BUY, InvestmentKind.SELL, InvestmentKind.DIVIDEND, InvestmentKind.QUOTE)
    val firstKind = original?.kind ?: initialKind.takeIf { it in kinds } ?: InvestmentKind.BUY
    val firstDate = rememberSaveable { original?.date ?: LocalDate.now(ZoneId.of("America/New_York")).toString() }
    val firstSymbol = original?.symbol ?: selected?.symbol.orEmpty()
    val firstName = original?.name ?: selected?.name?.takeUnless { it == firstSymbol }.orEmpty()
    val banks = snapshot.accounts.filter { it.kind == AccountKind.BANK && (!it.archived || it.id == original?.bankAccountId) }
    val preferred = rememberSettlementAccount(snapshot)
    val firstBank = original?.bankAccountId ?: if (initialAccountId == null) preferred else banks.firstOrNull { it.id == initialAccountId }?.id
    val initialShares = original?.shares?.takeIf { it > 0 }?.toString().orEmpty()
    val initialPrice = inputAmount(original?.priceMinor)
    val initialTwd = inputAmount(original?.us?.settledTwdMinor)
    val initialRate = original?.us?.usdTwdRate.orEmpty()
    val firstDividendDay = rememberSaveable { original?.takeIf { it.kind == InvestmentKind.DIVIDEND }?.date ?: today().toString() }
    val initialDividend = inputAmount(original?.takeIf { it.kind == InvestmentKind.DIVIDEND }?.amountMinor)
    val initialGross = inputAmount(original?.us?.grossDividendUsdMinor)
    val initialWithheld = original?.us?.withholdingUsdMinor?.let(Ledger::inputAmount).orEmpty()
    var kind by rememberSaveable { mutableStateOf(firstKind) }
    var date by rememberSaveable { mutableStateOf(firstDate) }
    var symbol by rememberSaveable { mutableStateOf(firstSymbol) }
    var editedName by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val cacheDir = LocalContext.current.cacheDir
    val cache = remember(cacheDir) { File(cacheDir, "us-listings.txt") }
    var listed by remember { mutableStateOf(emptyMap<String, String>()) }
    var cacheLoaded by remember { mutableStateOf(false) }
    var refreshRequested by remember { mutableStateOf(false) }
    LaunchedEffect(cache) {
        listed = withContext(Dispatchers.IO) { UsSecurityDirectory.cached(cache) }
        cacheLoaded = true
    }
    val directory = remember(listed, snapshot.investments) { UsSecurityDirectory(listed, snapshot.investments) }
    val exact = remember(symbol, directory) { directory.exact(symbol) }
    val name = editedName ?: if (symbol.trim().equals(firstSymbol, true) && (original != null || firstName.isNotBlank()))
        firstName else exact?.name.orEmpty()
    val suggestions = remember(symbol, searching, directory, exact) {
        if (searching && exact == null) directory.matches(symbol) else emptyList()
    }
    LaunchedEffect(symbol, searching, cacheLoaded, refreshRequested) {
        if (searching && cacheLoaded && !refreshRequested && symbol.isNotBlank() && symbol.all { it.code < 128 } &&
            (exact == null || exact.symbol in listed)) {
            delay(450)
            refreshRequested = true
        }
    }
    LaunchedEffect(refreshRequested) {
        if (refreshRequested) {
            try { listed = withContext(Dispatchers.IO) { refreshNames(cache) } }
            catch (_: IOException) { /* Cached names and manual ticker input remain available offline. */ }
        }
    }
    var shares by rememberSaveable { mutableStateOf(initialShares) }
    var price by rememberSaveable { mutableStateOf(initialPrice) }
    var twd by rememberSaveable { mutableStateOf(initialTwd) }
    // A broker's actual debit/credit belongs to a particular execution. Compare
    // normalized values, so retyping the same price or reverting an edit is safe.
    fun execution(side: InvestmentKind, ticker: String, quantity: String, unitPrice: String, tradeDate: String): String {
        val qty = quantity.trim().toLongOrNull()
        val priceMinor = runCatching { Ledger.parseAmount(unitPrice) }.getOrNull()
        return "${side.name}|${ticker.trim().uppercase(Locale.ROOT)}|$qty|$priceMinor|$tradeDate"
    }
    val terms = execution(kind, symbol, shares, price, date)
    var acceptedTerms by rememberSaveable(id) {
        mutableStateOf(execution(firstKind, firstSymbol, initialShares, initialPrice, firstDate))
    }
    var reviewingCash by rememberSaveable(id) { mutableStateOf(false) }
    var rate by rememberSaveable { mutableStateOf(initialRate) }
    var dividendDay by rememberSaveable { mutableStateOf(firstDividendDay) }
    var dividendTwd by rememberSaveable { mutableStateOf(initialDividend) }
    var grossUsd by rememberSaveable { mutableStateOf(initialGross) }
    var withheldUsd by rememberSaveable { mutableStateOf(initialWithheld) }
    var bank by rememberSaveable { mutableStateOf(firstBank) }
    val initialCashDay = original?.settlementDate
    var manualCashDay by rememberSaveable { mutableStateOf(initialCashDay) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val quote = kind == InvestmentKind.QUOTE
    val dividend = kind == InvestmentKind.DIVIDEND
    val trade = kind == InvestmentKind.BUY || kind == InvestmentKind.SELL
    val needsReview = trade && twd.isNotBlank() && terms != acceptedTerms
    val tradeDay = LocalDate.parse(date)
    val suggested = remember(kind, tradeDay) { if (trade) UsSettlementCalendar.estimate(tradeDay, kind) else null }
    val cashDay = manualCashDay ?: suggested?.toString()
    val receive = kind == InvestmentKind.SELL
    val dirty = kind != firstKind || date != firstDate || symbol != firstSymbol || (editedName != null && name != firstName) ||
        shares != initialShares || price != initialPrice || twd != initialTwd || rate != initialRate ||
        bank != firstBank || manualCashDay != initialCashDay || dividendDay != firstDividendDay ||
        dividendTwd != initialDividend || grossUsd != initialGross || withheldUsd != initialWithheld
    val close = rememberFormClose(dirty, busy, onClose)
    val dismissInput = inputDismissAction()
    fun assemble(): InvestmentEvent {
        val ticker = symbol.trim().uppercase(Locale.ROOT)
        require(ticker.isNotEmpty()) { "請填寫美股代號。" }
        require(UsInvestments.validSymbol(ticker) && (exact != null || directory.matches(ticker).none {
            it.name.substringBefore('（').equals(ticker, true)
        })) { "請選擇符合的美股代號，或直接輸入代號。" }
        if (!quote) require(bank != null && banks.any { it.id == bank }) { "請選擇台幣交割帳戶。" }
        if (dividend) {
            val net = readInvestmentAmount(dividendTwd, "台幣實收股息")
            val gross = grossUsd.takeIf(String::isNotBlank)?.let { readInvestmentAmount(it, "美元稅前股息") }
            val withheld = withheldUsd.takeIf(String::isNotBlank)?.let { readInvestmentAmount(it, "美元預扣稅", optional = true) }
            UsInvestments.checkDividendBreakdown(gross, withheld)
            return InvestmentEvent(id, dividendDay, kind, ticker, name.trim(), amountMinor = net, bankAccountId = bank,
                us = UsTradeDetails(grossDividendUsdMinor = gross, withholdingUsdMinor = withheld))
        }
        val qty = if (quote) 0L else shares.trim().toLongOrNull()?.takeIf { it > 0L }
            ?: throw IllegalArgumentException("成交股數請填大於零的整數。")
        val netTwd = if (quote || twd.isBlank()) null else readInvestmentAmount(twd, "台幣實收付")
        val fx = if (quote) rate.trim().takeIf(String::isNotEmpty) else original?.takeIf { it.kind == kind }?.us?.usdTwdRate
        if (quote || fx != null) require(fx != null && UsInvestments.validRate(fx)) { "請填寫有效的美元兌台幣匯率。" }
        if (!quote) {
            require(netTwd == null || cashDay != null) { "請依券商明細指定實際收付日。" }
            require(cashDay == null || cashDay >= date) { "收付日不能早於成交日。" }
        }
        return InvestmentEvent(id, date, kind, ticker, name.trim(), qty, readInvestmentAmount(price, "美元單價"),
            bankAccountId = bank.takeUnless { quote }, settlementDate = cashDay.takeUnless { quote },
            us = UsTradeDetails(settledTwdMinor = netTwd, usdTwdRate = fx))
    }
    EditorSheet(if (original == null) "新增美股紀錄" else "編輯美股紀錄", close, closeEnabled = !busy,
        footer = {
            val saveLabel = when {
                needsReview -> "核對台幣收付"
                trade && twd.isBlank() -> "儲存為待確認"
                else -> "儲存紀錄"
            }
            FormFooter(busy, error, feedback, saveLabel,
                "investment-save", {
                    val event = try { assemble() } catch (e: IllegalArgumentException) { error = e.message; return@FormFooter }
                    error = null
                    if (needsReview) {
                        dismissInput()
                        reviewingCash = true
                    } else onSave(event)
                })
        }) {
        if (switchMarket != null) InvestmentMarketPicker(true, dirty, busy, switchMarket)
        ChoiceField("紀錄類型", kind, kinds, { it.uiName() }, { next ->
            if (next != kind) { kind = next; manualCashDay = null; error = null }
        }, enabled = !busy)
        PlanningTextField(symbol, {
            if (!symbol.trim().equals(it.trim(), true)) editedName = null
            symbol = it; searching = true; error = null
        }, "美股代號或名稱", "investment-symbol", busy)
        for (candidate in suggestions) {
            TextButton(onClick = {
                symbol = candidate.symbol; editedName = null; searching = false; error = null; dismissInput()
            }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("us-symbol-${candidate.symbol}")) {
                Text("${candidate.symbol} · ${candidate.name}")
            }
        }
        PlanningTextField(name, { editedName = it; searching = false; error = null }, "名稱（選填）", "investment-name", busy)
        if (trade) PlanningTextField(shares, { shares = it; error = null }, "成交股數（整股）", "investment-shares", busy, amount = true)
        if (!dividend) PlanningTextField(price, { price = it; error = null },
            if (quote) "每股估值（美元）" else "成交單價（美元）", "investment-price", busy, amount = true)
        if (trade) {
            PlanningCard("investment-us-settlement", compact = true) {
                Text("台幣交割", color = Accent, style = MaterialTheme.typography.titleSmall)
                PlanningTextField(twd, {
                    if (it != twd) acceptedTerms = terms
                    twd = it
                    error = null
                },
                    if (receive) "實收台幣（已扣費稅）" else "實扣台幣（含費稅）", "investment-us-twd", busy, amount = true)
                if (twd.isBlank()) Text("填券商實際收付額，留白則保留待核對。", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (needsReview) Text("成交內容已變更。請重填台幣金額，或於儲存前確認原金額。",
                    color = Caution, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("investment-us-stale"))
                UsExecutionSummary(shares, price, twd)
            }
        }
        if (dividend) PlanningTextField(dividendTwd, { dividendTwd = it; error = null }, "實收台幣股息（已扣費稅）",
            "investment-dividend-twd", busy, amount = true)
        if (quote) PlanningTextField(rate, { rate = it; error = null }, "估值匯率（1 美元兌台幣）", "investment-us-rate", busy, amount = true)
        OutlinedButton({ dismissInput(); picking = if (dividend) "dividend" else "trade" }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("investment-date")) {
            Icon(Icons.Default.CalendarToday, null)
            val label = when {
                dividend -> "實際入帳日　$dividendDay"
                quote -> "估值日期　$date"
                else -> "美股成交日　$date"
            }
            Text(label, Modifier.padding(start = 8.dp))
        }
        if (!quote) {
            val bankIds = banks.map { it.id }
            ChoiceField(if (dividend) "股息入帳帳戶" else "台幣交割帳戶", bank?.takeIf { it in bankIds }, bankIds, { key -> banks.first { it.id == key }.name },
                { bank = it; error = null }, enabled = !busy)
        }
        if (dividend) ExpandableDetails("美元配息明細（選填）", "investment-dividend-details") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlanningTextField(grossUsd, { grossUsd = it; error = null }, "稅前股息（美元）", "investment-dividend-gross", busy, amount = true)
                PlanningTextField(withheldUsd, { withheldUsd = it; error = null }, "預扣稅（美元）", "investment-dividend-tax", busy, amount = true)
            }
        }
        if (trade) {
            OutlinedButton({ dismissInput(); picking = "cash" }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("investment-effective-date")) {
                Icon(Icons.Default.CalendarToday, null)
                val label = if (receive) "入帳日" else "扣款日"
                val prefix = when {
                    cashDay == null -> "請選擇"
                    manualCashDay == null -> "預填"
                    twd.isBlank() -> "預計"
                    else -> ""
                }
                Text("$prefix$label　${cashDay.orEmpty()}", Modifier.padding(start = 8.dp))
            }
            if (manualCashDay != null && suggested != null && manualCashDay != suggested.toString()) {
                TextButton({ dismissInput(); manualCashDay = null; error = null }, enabled = !busy) {
                    Text("改用預填日期 $suggested")
                }
            }
            if (!needsReview) TradeCashPreview(snapshot, runCatching { assemble() }.getOrNull(), thresholdMinor)
        }
        if (original != null) TextButton(onClick = { dismissInput(); onDelete() }, enabled = !busy,
            modifier = Modifier.testTag("investment-delete")) { Text("刪除這筆紀錄", color = Coral) }
    }
    if (reviewingCash && needsReview) {
        val hidden = LocalAmountsHidden.current
        // A one-time reveal applies only to this dialog, never the rest of the app.
        var revealed by remember(hidden, terms, twd, cashDay) { mutableStateOf(false) }
        val masked = hidden && !revealed
        val side = if (receive) "賣出" else "買進"
        val action = if (receive) "實收" else "實扣"
        AlertDialog(
            onDismissRequest = { reviewingCash = false },
            title = { Text("沿用原台幣金額？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("成交日 $date")
                    Text("$side ${symbol.trim().uppercase(Locale.ROOT)}" + if (masked) " · ••••" else " · $shares 股 × US$ $price")
                    Text("收付日 $cashDay")
                    Text("$action NT$ " + if (masked) "••••" else twd)
                    Text("請依券商明細核對含費稅的實際收付。", color = Muted)
                }
            },
            confirmButton = {
                if (masked) {
                    TextButton(enabled = !busy, onClick = { revealed = true },
                        modifier = Modifier.testTag("investment-us-reveal-amount")) { Text("顯示金額以核對") }
                } else TextButton(enabled = !busy, modifier = Modifier.testTag("investment-us-confirm-amount"), onClick = {
                    reviewingCash = false
                    val event = try { assemble() } catch (e: IllegalArgumentException) {
                        error = e.message
                        return@TextButton
                    }
                    acceptedTerms = terms
                    onSave(event)
                }) { Text("金額正確，儲存") }
            },
            dismissButton = { TextButton(onClick = { reviewingCash = false }) { Text("返回修改") } }
        )
    }
    if (picking != null) {
        val initialDay = when (picking) {
            "cash" -> cashDay?.let(LocalDate::parse) ?: tradeDay
            "dividend" -> LocalDate.parse(dividendDay)
            else -> tradeDay
        }
        InvestmentDatePicker(initialDay, { picking = null }) { picked ->
            when (picking) {
                "cash" -> manualCashDay = picked.toString()
                "dividend" -> dividendDay = picked.toString()
                else -> if (date != picked.toString()) {
                    date = picked.toString()
                    if (original?.us?.settledTwdMinor == null && initialCashDay == manualCashDay) manualCashDay = null
                }
            }
            error = null
            picking = null
        }
    }
}

@Composable
private fun UsExecutionSummary(shares: String, price: String, amount: String) {
    val qty = shares.trim().toLongOrNull()?.takeIf { it > 0 } ?: return
    val usd = runCatching { Math.multiplyExact(qty, readInvestmentAmount(price, "美元單價")) }.getOrNull() ?: return
    val twd = runCatching { readInvestmentAmount(amount, "台幣實收付") }.getOrNull()
    val rate = twd?.toBigDecimal()?.divide(usd.toBigDecimal(), 4, RoundingMode.HALF_UP)
    val hidden = LocalAmountsHidden.current
    val totalLabel = "成交 US$ ${exactMoneyFormatter()(usd)}"
    val rateLabel = if (rate == null) "" else " · 含費稅實際匯率 ${if (hidden) "••••" else rate.toPlainString()}"
    Text(totalLabel + rateLabel, Modifier.testTag("investment-us-execution"), color = Muted, style = MaterialTheme.typography.bodySmall)
}
