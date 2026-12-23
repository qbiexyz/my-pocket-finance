package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.work.*
import com.qbiexyz.mypocketfinance.core.CloseMarket
import com.qbiexyz.mypocketfinance.core.CloseRange
import com.qbiexyz.mypocketfinance.core.OfficialClose
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import com.qbiexyz.mypocketfinance.market.TaiwanClose
import com.qbiexyz.mypocketfinance.market.TaiwanMarketData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.*
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal object QuoteSyncSchedule {
    val taipei: ZoneId = ZoneId.of("Asia/Taipei")
    private val publicationTime = LocalTime.of(18, 0)
    private const val AUTOMATIC = "closing-prices-download"
    private const val MANUAL = "closing-prices-manual"

    fun eligibleDate(now: Instant): LocalDate {
        val local = now.atZone(taipei)
        return if (local.toLocalTime() < publicationTime) local.toLocalDate().minusDays(1) else local.toLocalDate()
    }

    fun refresh(context: Context) {
        // An explicit retry also bypasses a previous manual attempt's backoff.
        UsQuoteSchedule.enqueue(context, ExistingWorkPolicy.REPLACE)
        enqueue(context, MANUAL, ExistingWorkPolicy.REPLACE)
    }

    fun enqueueRefresh(context: Context): Operation {
        UsQuoteSchedule.enqueue(context, ExistingWorkPolicy.KEEP)
        return enqueue(context, AUTOMATIC, ExistingWorkPolicy.KEEP)
    }

    fun continueBackfill(context: Context, tags: Set<String>): Operation =
        enqueue(context, if (MANUAL in tags) MANUAL else AUTOMATIC, ExistingWorkPolicy.APPEND_OR_REPLACE)

    private fun enqueue(context: Context, name: String, policy: ExistingWorkPolicy): Operation {
        val work = OneTimeWorkRequestBuilder<QuoteDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
            .addTag(name)
        if (policy == ExistingWorkPolicy.APPEND_OR_REPLACE) work.setInitialDelay(15, TimeUnit.SECONDS)
        return WorkManager.getInstance(context).enqueueUniqueWork(name, policy, work.build())
    }

    fun schedule(context: Context, now: Instant = Instant.now()): Operation {
        val nextTaiwan = eligibleDate(now).plusDays(1).atTime(publicationTime).atZone(taipei).toInstant()
        val nextUs = UsQuoteSchedule.eligible(now).plusDays(1).atTime(UsQuoteSchedule.publication).atZone(UsQuoteSchedule.zone).toInstant()
        val next = minOf(nextTaiwan, nextUs)
        val work = OneTimeWorkRequestBuilder<QuoteClockWorker>()
            .setInitialDelay(Duration.between(now, next)).build()
        return WorkManager.getInstance(context).enqueueUniqueWork("closing-prices-${next.epochSecond}", ExistingWorkPolicy.KEEP, work)
    }
}

class QuoteClockWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        QuoteSyncSchedule.schedule(applicationContext).result.get()
        QuoteSyncSchedule.enqueueRefresh(applicationContext).result.get()
        Result.success()
    }
}

class QuoteDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        downloadLock.withLock { download() }
    }

    private suspend fun download(): Result {
        val repo = LedgerRepository.get(applicationContext)
        val now = Instant.now()
        repo.activateClosingPrices(now.atZone(QuoteSyncSchedule.taipei).toLocalDate())
        val through = QuoteSyncSchedule.eligibleDate(now)
        val ranges = repo.pendingCloseRanges(through)
        if (ranges.isEmpty()) return Result.success()
        var progressed = false
        val outcome = syncCloseBatch(ranges, through, TaiwanMarketData()::daily, { dates, prices ->
            repo.saveCloseRanges(dates, prices).also { if (it) progressed = true }
        })
        recordQuoteAttempt(applicationContext, ranges.first().generation, through, outcome)
        if (outcome == QuoteBatchResult.SAVE_FAILED) return Result.retry()
        // A purchase or a restore can change the pending set while a request is in flight.
        if (repo.pendingCloseRanges(through).isEmpty()) return Result.success()
        if (!progressed) return Result.retry()
        // A long but healthy offline backlog should not accumulate exponential failure backoff.
        QuoteSyncSchedule.continueBackfill(applicationContext, tags).result.get()
        return Result.success()
    }
    private companion object { val downloadLock = Mutex() }
}

internal enum class QuoteBatchResult { COMPLETE, BACKLOG, AWAITING_REPORT, FETCH_FAILED, SAVE_FAILED, STALE }

// Both requests are for a whole market on a date. The list of held symbols stays on the device.
internal suspend fun syncCloseBatch(
    ranges: List<CloseRange>, through: LocalDate,
    daily: (LocalDate, CloseMarket) -> List<TaiwanClose>,
    save: suspend (List<CloseRange>, List<OfficialClose>) -> Boolean,
    maxDays: Int = 5
): QuoteBatchResult {
    val dates = sortedSetOf<LocalDate>()
    for (range in ranges) {
        var day = range.from
        while (day <= range.through) {
            dates += day
            day = day.plusDays(1)
        }
    }
    if (dates.isEmpty()) return QuoteBatchResult.COMPLETE
    // Update the latest valuation first while also making progress on the oldest gap.
    val batch = (listOf(dates.last()) + dates.headSet(dates.last())).take(maxDays)
    var outcome = if (batch.size == dates.size) QuoteBatchResult.COMPLETE else QuoteBatchResult.BACKLOG
    val published = mutableMapOf<CloseMarket, LocalDate>()
    val checkedLatest = mutableSetOf<CloseMarket>()
    var readFailed = false
    fun read(day: LocalDate, market: CloseMarket): List<TaiwanClose>? {
        if (day == through) checkedLatest += market
        val rows = try { daily(day, market) } catch (_: IOException) { readFailed = true; return null }
        if (rows.isNotEmpty() && (published[market] ?: LocalDate.MIN) < day) published[market] = day
        return rows
    }
    for (day in batch) {
        coroutineContext.ensureActive()
        readFailed = false
        val wanted = ranges.filter { day in it.from..it.through }.map { it.copy(from = day, through = day) }
        val symbols = wanted.mapTo(mutableSetOf()) { it.symbol }
        val found = mutableMapOf<String, OfficialClose>()
        val ambiguous = mutableSetOf<String>()
        var bothPublished = true
        for (market in CloseMarket.entries) {
            val rows = read(day, market)
            if (rows == null) { bothPublished = false; continue }
            if (rows.isEmpty()) {
                // On a holiday and before publication the official endpoints can return identical empty responses.
                // Only close that gap once a later session has actually been published by this market.
                if (day < through && (published[market] ?: LocalDate.MIN) <= day && market !in checkedLatest) read(through, market)
                if ((published[market] ?: LocalDate.MIN) <= day) bothPublished = false
            }
            for (row in rows) if (row.symbol in symbols) {
                val close = OfficialClose(row.symbol, day.toString(), row.priceMinor, market)
                if (found.put(row.symbol, close) != null) ambiguous += row.symbol
            }
        }
        val verified = wanted.filter { it.symbol !in ambiguous && (it.symbol in found || bothPublished) }
        if (verified.size != wanted.size) {
            if (readFailed || ambiguous.isNotEmpty()) outcome = QuoteBatchResult.FETCH_FAILED
            else if (outcome != QuoteBatchResult.FETCH_FAILED) outcome = QuoteBatchResult.AWAITING_REPORT
        }
        if (verified.isNotEmpty()) {
            val saved = try {
                save(verified, verified.mapNotNull { found[it.symbol] })
            } catch (_: SQLiteException) {
                return QuoteBatchResult.SAVE_FAILED
            } catch (_: IllegalArgumentException) {
                return QuoteBatchResult.SAVE_FAILED
            }
            if (!saved) return QuoteBatchResult.STALE
        }
    }
    return outcome
}
