package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.ai.*
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FinancialAdvisorPanel(snapshot: LedgerSnapshot, state: AiUiState, onSettings: () -> Unit,
    onAsk: ((String, AdvisorIntent?) -> Unit)?, onTransaction: (Transaction) -> Unit,
    onInvestment: ((String) -> Unit)? = null, asOf: LocalDate = today(),
    review: (@Composable () -> Unit)? = null) {
    var topic by rememberSaveable { mutableStateOf(AdvisorTopic.WEEK) }
    var security by rememberSaveable { mutableStateOf("") }
    var scenario by rememberSaveable { mutableStateOf("") }
    var card by rememberSaveable { mutableStateOf("") }
    var question by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var sources by rememberSaveable { mutableStateOf(false) }
    val dismiss = inputDismissAction()
    LaunchedEffect(state.advisorIntent) {
        val intent = state.advisorIntent ?: return@LaunchedEffect
        message = ""
        question = ""
        if (intent.topic == AdvisorTopic.SOURCES) sources = true
        else if (intent.topic == AdvisorTopic.CLARIFY) message = intent.clarification
        else {
            sources = false
            topic = intent.topic
            if (topic == AdvisorTopic.CASH) scenario = intent.investment
            if (topic == AdvisorTopic.POSITION && intent.security.isNotBlank()) security = intent.security.trim()
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val firstLabel = if (review == null) "本週摘要" else "收支回顧"
        listOf(AdvisorTopic.WEEK to firstLabel, AdvisorTopic.CASH to "月底試算", AdvisorTopic.POSITION to "單檔損益").forEach { (choice, label) ->
            FilterChip(topic == choice, { dismiss(); topic = choice; sources = false; message = "" }, enabled = !state.busy,
                label = { Text(label) }, modifier = Modifier.testTag("advisor-${choice.name}"))
        }
    }
    if (LocalAmountsHidden.current) {
        Text(if (review == null) "已隱藏財務助理的金額與來源。" else "已隱藏金額與明細，點右上角眼睛即可查看。", color = Muted)
        return
    }
    when (topic) {
        AdvisorTopic.CASH -> CashPanel(snapshot, asOf, scenario, { scenario = it }, card, { card = it }, sources, onTransaction)
        AdvisorTopic.WEEK -> if (review != null) review() else AdvisorCalculation(snapshot, asOf, calculate = { FinancialAdvisor.week(snapshot, asOf) }) {
            WeeklyResult(it, sources, onTransaction)
        }
        AdvisorTopic.POSITION -> PositionPanel(snapshot, asOf, security, { security = it }, sources, onInvestment)
        else -> Unit
    }
    if (review == null || topic != AdvisorTopic.WEEK) {
        TextButton({ sources = !sources }, Modifier.testTag("advisor-sources")) { Text(if (sources) "收合計算來源" else "查看計算來源") }
    }
    if (state.configured && onAsk != null) {
        HorizontalDivider()
        OutlinedTextField(question, { if (it.length <= 500) question = it }, Modifier.fillMaxWidth().testTag("advisor-question"),
            label = { Text("問財務助理") }, placeholder = { Text("如果再投入 5,000 元，月底銀行還有多少？") }, maxLines = 3, enabled = !state.busy)
        Text("只傳這次問題與上個主題，金額、持股與明細在手機計算。", color = Muted, style = MaterialTheme.typography.bodySmall)
        Button({ dismiss(); message = ""; onAsk(question, AdvisorIntent(topic)) }, Modifier.fillMaxWidth().testTag("advisor-ask"),
            enabled = question.isNotBlank() && !state.busy) { Text(if (state.busy) "處理中…" else "詢問") }
    } else if (!state.configured && onAsk != null) TextButton(onSettings) { Text("設定 AI 以使用自然語言追問") }
    (state.message ?: message).takeIf { it.isNotBlank() }?.let { Text(it, color = Muted) }
}

@Composable
internal fun <T> AdvisorCalculation(vararg inputs: Any?, calculate: () -> T, content: @Composable (T) -> Unit) {
    key(inputs.asList()) {
        val result by produceState<Result<T>?>(null) {
            value = withContext(Dispatchers.Default) { runCatching(calculate) }
        }
        val data = result
        when {
            data == null -> LinearProgressIndicator()
            data.isSuccess -> content(data.getOrThrow())
            else -> Text("無法計算，請檢查帳本金額與日期。", color = Coral)
        }
    }
}

private fun inputAmount(text: String) = runCatching { Ledger.parseAmount(text.trim()).also { require(it >= 0) } }.getOrNull()

@Composable
private fun AmountField(value: String, onValue: (String) -> Unit, label: String, tag: String) {
    OutlinedTextField(value, { if (it.length <= 22) onValue(it) }, Modifier.fillMaxWidth().testTag(tag), label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
        isError = value.isNotBlank() && inputAmount(value) == null)
}

@Composable
internal fun PendingIncomeNote(projection: CashProjection) {
    if (projection.overdueIncome.isEmpty()) return
    Text("逾期未確認收入 ${money(projection.overdueIncomeMinor)} 未計入，若全部到帳則為 ${money(projection.projectedIfPaid)}。",
        color = Caution, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("overdue-income"))
}

@Composable
private fun CashPanel(snapshot: LedgerSnapshot, asOf: LocalDate, scenario: String, onScenario: (String) -> Unit,
    card: String, onCard: (String) -> Unit, sources: Boolean, onTransaction: (Transaction) -> Unit) {
    val app = LocalContext.current.applicationContext
    val preferences = remember(app) { app.getSharedPreferences("financial_advisor", Context.MODE_PRIVATE) }
    var reserve by remember { mutableStateOf(if (preferences.contains("bank_reserve")) preferences.getLong("bank_reserve", 0L) else null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    val dismiss = inputDismissAction()
    val format = moneyFormatter()
    AmountField(scenario, onScenario, "預計投入（新台幣）", "advisor-investment")
    ExpandableDetails("卡費與現金保留額", "advisor-preferences") {
        AmountField(card, onCard, "今天後至月底預計從銀行繳的卡費總額", "advisor-card")
        Text("留白會計入已排定的還款和未繳帳單餘額。自行填寫時，請包含已排定的還款。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (editing) {
            AmountField(draft, { draft = it }, "銀行保留額（留白可移除）", "advisor-reserve")
            TextButton({ dismiss(); reserve = inputAmount(draft)
                preferences.edit().apply { reserve?.let { putLong("bank_reserve", it) } ?: remove("bank_reserve") }.apply()
                editing = false }, enabled = draft.isBlank() || inputAmount(draft) != null, modifier = Modifier.testTag("advisor-save-reserve")) { Text("儲存保留額") }
        } else TextButton({ draft = reserve?.let(Ledger::inputAmount).orEmpty(); editing = true }, Modifier.testTag("advisor-edit-reserve")) {
            Text(reserve?.let { "銀行保留額 ${format(it)} · 編輯" } ?: "設定銀行保留額")
        }
    }
    val investment = if (scenario.isBlank()) 0L else inputAmount(scenario) ?: return
    val cardTotal = if (card.isBlank()) null else inputAmount(card) ?: return
    AdvisorCalculation(snapshot, asOf, investment, reserve, cardTotal,
        calculate = { FinancialAdvisor.cash(snapshot, asOf, investment, reserve, cardTotal) }) { result ->
        Text("至 ${result.through} " + if (result.unknownSettlements == 0) "預估銀行餘額" else "已知收付後銀行餘額", color = Muted)
        Text(format(result.projected), Modifier.testTag("advisor-projected"), style = MaterialTheme.typography.headlineSmall)
        PendingIncomeNote(result)
        if (result.unknownSettlements > 0) {
            Text("美股 ${result.unknownSettlements} 筆台幣交割款待確認，暫未計入。", color = Caution, style = MaterialTheme.typography.bodySmall)
        }
        if (result.possibleCardPayments > 0L)
            Text("帳單已抵扣可能屬本期的繳款 ${format(result.possibleCardPayments)}，請到帳單核對。", color = Caution, style = MaterialTheme.typography.bodySmall)
        if (result.overdueExpenses > 0L)
            Text("已計入本月逾期固定支出 ${format(result.overdueExpenses)}。七日預估另列此風險。", color = Muted, style = MaterialTheme.typography.bodySmall)
        result.reserveDifference?.let { delta -> Text(if (delta >= 0) "高於或等於保留額，餘裕 ${format(delta)}" else "低於保留額，差額 ${format(delta)}", color = balanceColor(delta)) }
        Text("未記日常開支與未提供繳款日期的卡費未估入。固定款項計入本月待付支出和今天起的預計收入。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (sources) {
            val names = snapshot.accounts.associate { it.id to it.name }
            Text("今日銀行存款 ${format(result.deposits)}", style = MaterialTheme.typography.titleSmall)
            result.bankBalances.forEach { (id, amount) -> Text("${names[id]} · ${format(amount)}", color = Muted) }
            Text("已排定銀行淨異動 ${format(result.bookedChange)}（含還款 ${format(result.bookedCardPayments)}）")
            AdvisorTransactions(result.futureTransactions, onTransaction)
            result.futureInvestments.forEach { event -> Text("${event.cashDate} · ${event.symbol} ${investmentKindLabel(event.kind)} · ${names[event.bankAccountId]} ${format(Investments.bankChange(event))}") }
            Text("待確認固定收入 ${format(result.recurringIncome)} · 固定支出 ${format(result.recurringExpense)}")
            result.recurring.forEach { Text("${it.dueDate} · ${it.rule.title} · ${format(it.rule.amountMinor)}", color = Muted) }
            result.overdueIncome.forEach {
                Text("未計入 · ${it.dueDate} · ${it.rule.title} · ${format(it.rule.amountMinor)}", color = Caution)
            }
            Text("另扣卡費 ${format(result.additionalCardPayments)} · 模擬投入 ${format(result.scenario)}")
            Text("未繳卡債合計 ${format(result.creditOutstanding)}，未提供扣款日的卡債不自動列入預估。", color = Muted)
        }
    }
}

@Composable
private fun WeeklyResult(digest: WeeklyDigest, sources: Boolean, onTransaction: (Transaction) -> Unit) {
    val format = moneyFormatter()
    val week = digest.current
    Text("${week.start}～${week.end}", color = Muted)
    Text("本週淨支出 ${format(week.totals.expenseMinor)}", Modifier.testTag("advisor-weekly-result"), style = MaterialTheme.typography.titleLarge)
    Text("收入 ${format(week.totals.incomeMinor)} · 結餘 ${format(week.totals.netMinor)}")
    if (digest.baselineAvailable) {
        Text("前四週同期平均淨支出 ${TwdDisplay.average(digest.previousTotal, digest.history.size)}")
        digest.largestChange?.let {
            Text("變動最大的是${it.major}，本週 ${format(it.current)}，前四週同期平均 ${TwdDisplay.average(it.previousTotal, digest.history.size)}。")
        }
    } else Text("前四週同期的支出紀錄不足，暫不比較。", color = Muted)
    if (sources) {
        Text("本週明細", style = MaterialTheme.typography.titleSmall)
        AdvisorTransactions(week.transactions, onTransaction)
        if (digest.baselineAvailable) digest.history.forEach {
            ExpandableDetails("${it.start}～${it.end} · 淨支出 ${format(it.totals.expenseMinor)}", "advisor-week-${it.start}") {
                AdvisorTransactions(it.transactions, onTransaction)
            }
        }
    }
}

@Composable
internal fun AdvisorTransactions(rows: List<Transaction>, onTransaction: (Transaction) -> Unit, tagPrefix: String = "advisor-tx") {
    val format = moneyFormatter()
    var limit by remember(rows) { mutableIntStateOf(20) }
    if (rows.isEmpty()) Text("此期間沒有對應交易。", color = Muted)
    rows.take(limit).forEach { tx ->
        TextButton({ onTransaction(tx) }, Modifier.fillMaxWidth().testTag("$tagPrefix-${tx.id}")) {
            Text("${tx.date} · ${typeLabel(tx.type)} · ${tx.title} · ${format(tx.amountMinor)}")
        }
    }
    if (rows.size > limit) TextButton({ limit += 20 }) { Text("顯示更多明細") }
}

@Composable
private fun PositionPanel(snapshot: LedgerSnapshot, asOf: LocalDate, security: String, select: (String) -> Unit, sources: Boolean,
    onInvestment: ((String) -> Unit)?) {
    val format = moneyFormatter()
    AdvisorCalculation(snapshot, asOf, calculate = { FinancialAdvisor.portfolio(snapshot, asOf) }) { portfolio ->
        if (portfolio.positions.isEmpty()) {
            Text("先在「帳戶 → 投資」記一筆成交，即可查看單檔損益。", color = Muted)
        } else {
            val position = portfolio.positions.singleOrNull { it.symbol.equals(security, true) }
                ?: portfolio.positions.singleOrNull { it.name.equals(security, true) }
                ?: portfolio.positions.singleOrNull()?.takeIf { security.isBlank() }
            ChoiceField("股票／ETF", position, portfolio.positions, { "${it.symbol} · ${it.name}" }, { select(it.symbol) })
            if (position == null) {
                if (security.isNotBlank()) Text("帳本無法唯一對應「$security」，請選擇標的。", color = Muted)
            } else {
                val missing = if ((position.us?.pendingCount ?: 0) > 0) "待確認交割" else "待估價"
                Text("累計損益 " + (position.totalGainMinor?.let(format) ?: missing), Modifier.testTag("advisor-gain"), style = MaterialTheme.typography.titleLarge)
                Text("已實現 ${position.realizedMinor?.let(format) ?: missing} · 實收股息 ${format(position.dividendsMinor)}")
                Text("未實現 " + (position.unrealizedMinor?.let(format) ?: missing))
                position.priceDate?.let { Text("估值日期 $it", color = Muted) }
                if (onInvestment != null) TextButton({ onInvestment(position.symbol) }, Modifier.testTag("advisor-open-investment")) {
                    Text("查看這檔成交明細")
                }
                if (sources) {
                    Text("剩餘成本 ${position.costMinor?.let(format) ?: missing} · 持有 ${if (LocalAmountsHidden.current) "••••" else position.shares} 股")
                    Text("累計損益包含已實現、未實現與實收股息。", color = Muted)
                    snapshot.investments.asReversed().filter { it.symbol == position.symbol && it.date <= asOf.toString() }.forEach { event ->
                        val amount = if (LocalAmountsHidden.current) "••••"
                        else if (event.kind == InvestmentKind.DIVIDEND) "實收 NT$ " + format(event.amountMinor)
                        else if (event.us != null) {
                            val quote = "US$ ${exactMoney(event.priceMinor)}"
                            if (event.kind == InvestmentKind.QUOTE) quote else
                                "$quote · " + (event.us?.settledTwdMinor?.let { "交割 NT$ ${format(it)}" } ?: "台幣交割待確認")
                        } else when (event.kind) {
                            InvestmentKind.BUY, InvestmentKind.SELL -> "${event.shares} 股 × ${exactMoney(event.priceMinor)} · 費 ${format(event.feeMinor)}／稅 ${format(event.taxMinor)}"
                            InvestmentKind.QUOTE -> exactMoney(event.priceMinor)
                            else -> format(event.amountMinor)
                        }
                        Text("${event.date} · ${investmentKindLabel(event.kind)} · $amount", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

internal fun investmentKindLabel(kind: InvestmentKind) = when (kind) {
    InvestmentKind.BUY -> "買進"; InvestmentKind.SELL -> "賣出"; InvestmentKind.DIVIDEND -> "配息"
    InvestmentKind.QUOTE -> "估價"; InvestmentKind.DEPOSIT -> "入金"; InvestmentKind.WITHDRAW -> "出金"
}
