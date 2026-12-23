package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.qbiexyz.mypocketfinance.core.CloseRange
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

private const val ATTEMPT_PREFS = "official_close_attempt"

internal fun recordQuoteAttempt(context: Context, generation: Long, through: LocalDate, result: QuoteBatchResult, usMarket: Boolean = false) {
    context.getSharedPreferences(if (usMarket) "us_close_attempt" else ATTEMPT_PREFS, Context.MODE_PRIVATE).edit()
        .putLong("generation", generation).putString("through", through.toString()).putString("result", result.name).apply()
}

internal fun matchingQuoteAttempt(prefs: SharedPreferences, pending: List<CloseRange>, through: LocalDate): QuoteBatchResult? {
    val generation = pending.firstOrNull()?.generation ?: return null
    if (generation != prefs.getLong("generation", -1) || prefs.getString("through", null) != through.toString()) return null
    return QuoteBatchResult.entries.find { it.name == prefs.getString("result", null) }
}

internal data class QuoteStatus(val message: String, val button: String = "更新收盤價", val enabled: Boolean = true)

internal fun describeQuotes(through: LocalDate, pending: List<CloseRange>, held: Boolean, lastClose: String?,
                            running: Boolean, queued: Boolean, online: Boolean, attempt: QuoteBatchResult?,
                            hasCoverage: Boolean = false): QuoteStatus {
    val first = pending.minOfOrNull { it.from }
    val last = lastClose?.let { " · 最近收盤 $it" }.orEmpty()
    if (!held && first == null) return QuoteStatus("目前無持股$last", enabled = false)
    if (running) return QuoteStatus("正在更新收盤價$last", "更新中", false)
    if (first == null) {
        val message = when (lastClose) {
            null -> if (hasCoverage) "已核對至 $through · 尚無官方收盤價" else "等待首次收盤行情"
            through.toString() -> "收盤價已更新至 $lastClose"
            else -> "已核對至 $through$last"
        }
        return if (online) QuoteStatus(message) else QuoteStatus("$message · 離線", "待連線", false)
    }
    if (!online) return QuoteStatus("離線 · $first 起待補$last", if (queued) "待連線" else "排入更新", !queued)
    return when (attempt) {
        QuoteBatchResult.FETCH_FAILED -> QuoteStatus("行情讀取失敗 · $first 起待補$last", "重試")
        QuoteBatchResult.SAVE_FAILED -> QuoteStatus("行情儲存失敗 · $first 起待補$last", "重試")
        QuoteBatchResult.AWAITING_REPORT -> QuoteStatus("等待交易所確認行情 · $first 起待補$last", "重試")
        else -> QuoteStatus((if (queued) "已排程" else "等待更新") + " · $first 起待補$last")
    }
}

/** WorkManager owns queue state; coverage and prices always come from the current ledger. */
internal fun quoteStatus(context: Context, snapshot: LedgerSnapshot, heldSymbols: Set<String>, usMarket: Boolean = false): Flow<QuoteStatus> {
    val app = context.applicationContext
    val tag = if (usMarket) UsQuoteDownloadWorker::class.java.name else QuoteDownloadWorker::class.java.name
    val work = WorkManager.getInstance(app).getWorkInfosByTagFlow(tag)
    val target = flow {
        while (true) {
            val now = Instant.now()
            emit(if (usMarket) UsQuoteSchedule.eligible(now) else QuoteSyncSchedule.eligibleDate(now))
            delay(30_000)
        }
    }.distinctUntilChanged()
    return combine(work, onlineChanges(app), target) { jobs, online, through ->
        val pending = LedgerRepository.get(app).pendingCloseRanges(through, usMarket)
        val prefs = app.getSharedPreferences(if (usMarket) "us_close_attempt" else ATTEMPT_PREFS, Context.MODE_PRIVATE)
        val attempt = matchingQuoteAttempt(prefs, pending, through)
        val symbols = heldSymbols.ifEmpty { snapshot.investments.filter { (it.us != null) == usMarket }.mapTo(mutableSetOf()) { it.symbol } }
        val cutoff = through.toString()
        val lastClose = if (usMarket) snapshot.closeHistory.usPrices.asSequence().filter { it.symbol in symbols && it.date <= cutoff }.maxOfOrNull { it.date }
            else snapshot.closeHistory.prices.asSequence().filter { it.symbol in symbols && it.date <= cutoff }.maxOfOrNull { it.date }
        val status = describeQuotes(through, pending, heldSymbols.isNotEmpty(), lastClose,
            jobs.any { it.state == WorkInfo.State.RUNNING },
            jobs.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED },
            online, attempt, snapshot.closeHistory.coverage.any { it.symbol in symbols && it.from <= cutoff })
        if (usMarket) {
            val clipped = snapshot.investments.any { it.us != null && it.date < through.minusYears(2).plusDays(1).toString() }
            status.copy(message = status.message.replace("等待交易所確認行情", "等待行情公布（約延遲兩天）").replace("官方收盤", "收盤") +
                if (clipped) " · 免費回補近兩年" else "")
        } else status
    }.distinctUntilChanged().flowOn(Dispatchers.IO)
}

private fun onlineChanges(context: Context): Flow<Boolean> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: run {
        trySend(false)
        close()
        return@callbackFlow
    }
    fun validated(caps: NetworkCapabilities?) = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(validated(capabilities))
        }
        override fun onLost(network: Network) { trySend(false) }
    }
    manager.registerDefaultNetworkCallback(callback)
    trySend(validated(manager.getNetworkCapabilities(manager.activeNetwork)))
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()
