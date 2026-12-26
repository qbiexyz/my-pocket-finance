package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Edits replace their original fill in a private draft, preserving same-day order. */
@Composable
internal fun TradeCashPreview(snapshot: LedgerSnapshot, trade: InvestmentEvent?, thresholdMinor: Long) {
    if (trade == null || trade.bankAccountId == null) return
    if (LocalAmountsHidden.current) {
        Text("交割後預估 ••••", color = Muted, style = MaterialTheme.typography.bodySmall)
        return
    }
    if (trade.awaitingTwdSettlement) {
        Text("填入實際台幣後可預估餘額。留白可稍後核對。", color = Muted, style = MaterialTheme.typography.bodySmall)
        return
    }
    val today = rememberLedgerToday()
    val defaultId = rememberSettlementAccount(snapshot)
    val through = maxOf(today, LocalDate.parse(trade.cashDate))
    val span = ChronoUnit.DAYS.between(today, through)
    if (span > 366) {
        Text("交割日在一年後，暫不試算。", color = Muted, style = MaterialTheme.typography.bodySmall)
        return
    }
    key(snapshot, trade, today, thresholdMinor, defaultId) {
        val result by produceState<Result<List<AccountForecastDay>>?>(null) {
            delay(160)
            value = withContext(Dispatchers.Default) {
                runCatching {
                    val events = snapshot.investments.toMutableList()
                    val index = events.indexOfFirst { it.id == trade.id }
                    if (index == -1) events.add(trade) else events[index] = trade
                    val draft = snapshot.currentFormat().copy(investments = events)
                    CashForecast.days(draft, today, span.toInt(), thresholdMinor, defaultId)
                        .filter { it.accountId == trade.bankAccountId }
                }
            }
        }
        val rows = result?.getOrNull()
        val last = rows?.lastOrNull()
        if (rows == null || last == null) {
            Text(if (result == null) "試算中…" else "暫無法試算，請核對交易內容。", color = Muted, style = MaterialTheme.typography.bodySmall)
        } else {
            val low = CashForecast.warning(rows)
            Column(Modifier.testTag("investment-cash-preview")) {
                val label = if (trade.cashDate < today.toString()) "修改後今日預估" else "交割後預估"
                val amount = last.balanceMinor?.let { "NT$ ${money(it)}" } ?: "台幣款項待確認"
                Text("$label · $through　$amount", color = if (last.conservativeMinor.signum() < 0) Coral else if (last.risk > 0) Caution else Paper,
                    style = MaterialTheme.typography.bodyMedium)
                if (low != null && (low.knownGapMinor.signum() > 0 || low.warnLow || low.possibleGapMinor.signum() > 0)) {
                    val risk = when {
                        low.knownGapMinor.signum() > 0 -> "餘額不足 ${TwdDisplay.shortfall(low.knownGapMinor)}"
                        low.possibleGapMinor.signum() > 0 -> "若待核對款仍應付，尚差 ${TwdDisplay.shortfall(low.possibleGapMinor)}"
                        else -> "低於提醒門檻"
                    }
                    val qualifier = if (low.unknown) "已知款項" else ""
                    Text("${low.date} ${qualifier}$risk", color = if (low.conservativeMinor.signum() < 0) Coral else Caution,
                        style = MaterialTheme.typography.bodySmall)
                    low.safetyGapMinor?.takeIf { it.signum() > 0 && low.safetyMinor != 0L }?.let {
                        Text("補至安全餘額共需 ${TwdDisplay.shortfall(it)}", color = Caution, style = MaterialTheme.typography.bodySmall)
                    }
                    if (low.conservativeMinor != low.knownBalanceMinor)
                        Text("提醒未計入尚未入帳的薪資等收入", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                Text("含已排定收付、帳單與固定收支", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
