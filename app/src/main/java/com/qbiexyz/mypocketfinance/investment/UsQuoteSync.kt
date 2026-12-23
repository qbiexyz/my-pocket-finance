package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.work.*
import com.qbiexyz.mypocketfinance.core.CloseRange
import com.qbiexyz.mypocketfinance.core.UsClose
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import com.qbiexyz.mypocketfinance.market.*
import java.io.IOException
import java.time.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object UsQuoteSchedule {
    val zone: ZoneId = ZoneId.of("America/New_York")
    val publication: LocalTime = LocalTime.of(18, 0)
    fun eligible(now: Instant): LocalDate = now.atZone(zone).let {
        if (it.toLocalTime() < publication) it.toLocalDate().minusDays(1) else it.toLocalDate()
    }

    fun enqueue(context: Context, policy: ExistingWorkPolicy, delayMillis: Long = 0,
                manual: Boolean = policy == ExistingWorkPolicy.REPLACE): Operation {
        val work = OneTimeWorkRequestBuilder<UsQuoteDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
            .setInputData(workDataOf("manual" to manual))
        if (delayMillis > 0) work.setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        return WorkManager.getInstance(context).enqueueUniqueWork("us-closing-prices", policy, work.build())
    }
}

internal data class UsQuoteBatch(val dates: List<CloseRange>, val prices: List<UsClose>, val outcome: QuoteBatchResult)

private fun CloseRange.orderKey() = "$through:$symbol:$from"
private fun CloseRange.deferKey() = "wait:$generation:$symbol:$from:$through"

internal fun nextUsRange(pending: List<CloseRange>, previous: String?, now: Long, retryAt: (CloseRange) -> Long): CloseRange? {
    val ready = pending.filter { retryAt(it) <= now }.sortedBy { it.orderKey() }
    return if (previous == null) ready.lastOrNull() else ready.firstOrNull { it.orderKey() > previous } ?: ready.firstOrNull()
}

internal suspend fun fetchUsBatch(range: CloseRange, daily: (String, LocalDate, LocalDate) -> UsBars,
                                  rates: suspend (LocalDate, LocalDate) -> List<ReferenceFx>): UsQuoteBatch {
    val dates = generateSequence(range.from) { it.plusDays(1) }.takeWhile { it <= range.through }.toList()
    val sessions = dates.filterNot(UsSettlementCalendar::knownMarketClosure)
    val history = if (sessions.isEmpty()) null else daily(range.symbol, range.from, range.through)
    val prices = history?.prices.orEmpty().filterKeys { it in sessions && history?.published(it) == true }
    val fx = if (prices.isEmpty()) emptyList() else rates(prices.keys.min(), prices.keys.max())
    val confirmed = mutableListOf<CloseRange>()
    val closes = mutableListOf<UsClose>()
    var outcome = QuoteBatchResult.COMPLETE
    for (date in dates) {
        val price = prices[date]
        if (price != null) {
            val rate = fx.lastOrNull { it.date <= date && it.date >= date.minusDays(7) }
            if (rate == null) { outcome = QuoteBatchResult.FETCH_FAILED; continue }
            closes += UsClose(range.symbol, date.toString(), price, rate.rate, rate.date.toString())
        } else if (!UsSettlementCalendar.knownMarketClosure(date)) {
            if (outcome != QuoteBatchResult.FETCH_FAILED) outcome = QuoteBatchResult.AWAITING_REPORT
            continue
        }
        confirmed += range.copy(from = date, through = date)
    }
    return UsQuoteBatch(confirmed, closes, outcome)
}

class UsQuoteDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { lock.withLock { download() } }

    private suspend fun download(): Result {
        val repo = LedgerRepository.get(applicationContext)
        val now = Instant.now()
        repo.activateClosingPrices(now.atZone(QuoteSyncSchedule.taipei).toLocalDate())
        val through = UsQuoteSchedule.eligible(now)
        val pending = repo.pendingCloseRanges(through, usMarket = true)
        if (pending.isEmpty()) return Result.success()
        val prefs = applicationContext.getSharedPreferences("us_market_requests", Context.MODE_PRIVATE)
        val nowMillis = now.toEpochMilli()
        val expired = prefs.all.filter { (key, value) -> key.startsWith("wait:") && value is Long && value <= nowMillis }
        if (expired.isNotEmpty()) prefs.edit().apply { expired.keys.forEach { remove(it) } }.apply()
        fun retryAt(range: CloseRange) = prefs.getLong(range.deferKey(), 0L)
        val previous = prefs.getString("lastGroup", null)
        val manual = inputData.getBoolean("manual", false)
        val next = nextUsRange(pending, previous, nowMillis) { if (manual) 0L else retryAt(it) }
            ?: return continueWork(pending.minOf(::retryAt) - nowMillis)
        val last = prefs.getLong("requestMillis", 0L)
        if (nowMillis - last in 0 until 31_000L) return continueWork(31_000L - (nowMillis - last), manual)
        prefs.edit().putString("lastGroup", next.orderKey()).putLong("requestMillis", nowMillis).apply()
        val fx = ReferenceFxStore(applicationContext)
        val batch = try { fetchUsBatch(next, UsMarketData::bars) { first, lastDay -> fx.observations("USD", first, lastDay) } }
        catch (_: IOException) { UsQuoteBatch(emptyList(), emptyList(), QuoteBatchResult.FETCH_FAILED) }
        try { if (batch.dates.isNotEmpty()) repo.saveCloseRanges(batch.dates, emptyList(), batch.prices) }
        catch (_: SQLiteException) { return saveFailed(next, through) }
        catch (_: IllegalArgumentException) { return saveFailed(next, through) }
        recordQuoteAttempt(applicationContext, next.generation, through, batch.outcome, usMarket = true)
        val remaining = repo.pendingCloseRanges(through, usMarket = true)
        if (remaining.isEmpty()) return Result.success()
        // A missing or unpublished bar delays only its own dates. Other held symbols stay eligible.
        val editor = prefs.edit()
        for (range in remaining.filter { it.symbol == next.symbol && it.generation == next.generation &&
                it.from >= next.from && it.through <= next.through }) {
            val delay = when {
                batch.outcome == QuoteBatchResult.FETCH_FAILED -> Duration.ofMinutes(30)
                range.through < through.minusDays(3) -> Duration.ofDays(1)
                else -> Duration.ofHours(6)
            }
            editor.putLong(range.deferKey(), now.plus(delay).toEpochMilli())
        }
        editor.apply()
        return continueWork(remaining.minOf(::retryAt) - nowMillis)
    }

    private fun saveFailed(range: CloseRange, through: LocalDate): Result {
        recordQuoteAttempt(applicationContext, range.generation, through, QuoteBatchResult.SAVE_FAILED, usMarket = true)
        return Result.retry()
    }

    private fun continueWork(delayMillis: Long, manual: Boolean = false): Result {
        UsQuoteSchedule.enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE,
            delayMillis.coerceAtLeast(35_000L), manual).result.get()
        return Result.success()
    }
    private companion object { val lock = Mutex() }
}
