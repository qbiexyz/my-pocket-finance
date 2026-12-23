package com.qbiexyz.mypocketfinance.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate

@Entity(tableName = "accounts") data class AccountRow(@PrimaryKey val id: String, val payload: String)
@Entity(tableName = "categories") data class CategoryRow(@PrimaryKey val id: String, val payload: String)
@Entity(tableName = "transactions", indices = [Index("date")]) data class TransactionRow(@PrimaryKey val id: String, val date: String, val payload: String)
@Entity(tableName = "favorites") data class FavoriteRow(@PrimaryKey val id: String, val payload: String)
@Entity(tableName = "ledger_version") data class Revision(@PrimaryKey val id: Int = 1, val value: Long)
@Entity(tableName = "ledger_preferences") data class LedgerPreferencesRow(@PrimaryKey val id: Int = 1, val quickNames: String)
@Entity(tableName = "ledger_planning") data class LedgerPlanningRow(@PrimaryKey val id: Int = 1, val payload: String)
@Entity(tableName = "ledger_trash") data class LedgerTrashRow(@PrimaryKey val id: Int = 1, val payload: String)
@Entity(tableName = "ledger_investments") data class LedgerInvestmentRow(@PrimaryKey val id: Int, val payload: String)
@Entity(tableName = "official_closes", primaryKeys = ["symbol", "date"])
data class OfficialCloseRow(val symbol: String, val date: String, val priceMinor: Long, val source: String)
@Entity(tableName = "us_closes", primaryKeys = ["symbol", "date"])
data class UsCloseRow(val symbol: String, val date: String, val priceUsdMinor: Long, val usdTwdRate: String, val rateDate: String)
@Entity(tableName = "close_coverage", primaryKeys = ["symbol", "firstDay"])
data class CoverageRow(val symbol: String, val firstDay: String, val lastDay: String)
@Entity(tableName = "close_state")
data class CloseStateRow(@PrimaryKey val id: Int = 1, val startedOn: String? = null,
    val deviceStart: String? = null, val generation: Long = 0L)

@Dao interface LedgerDao {
    @Query("SELECT * FROM accounts") suspend fun accounts(): List<AccountRow>
    // Whole-snapshot writes insert categories in ledger order; keep that order explicit on reads.
    @Query("SELECT * FROM categories ORDER BY rowid") suspend fun categories(): List<CategoryRow>
    @Query("SELECT * FROM transactions ORDER BY date DESC, id DESC") suspend fun transactions(): List<TransactionRow>
    @Query("SELECT * FROM favorites ORDER BY rowid") suspend fun favorites(): List<FavoriteRow>
    @Query("SELECT * FROM ledger_preferences WHERE id=1") suspend fun preferences(): LedgerPreferencesRow?
    @Query("SELECT substr(CAST(payload AS BLOB), :offset, :size) FROM ledger_planning WHERE id=1")
    suspend fun planningChunk(offset: Int, size: Int): ByteArray?
    @Query("SELECT * FROM ledger_trash WHERE id=1") suspend fun trash(): LedgerTrashRow?
    @Query("SELECT * FROM ledger_investments ORDER BY id") suspend fun investments(): List<LedgerInvestmentRow>
    @Query("DELETE FROM ledger_investments") suspend fun clearInvestments()
    @Query("SELECT * FROM official_closes ORDER BY symbol, date") suspend fun prices(): List<OfficialCloseRow>
    @Query("SELECT * FROM us_closes ORDER BY symbol, date") suspend fun usPrices(): List<UsCloseRow>
    @Query("DELETE FROM us_closes") suspend fun clearUsPrices()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun usPrices(rows: List<UsCloseRow>)
    @Query("SELECT * FROM close_coverage ORDER BY symbol, firstDay") suspend fun coverage(): List<CoverageRow>
    @Query("SELECT * FROM close_state WHERE id=1") suspend fun closeState(): CloseStateRow?
    @Query("DELETE FROM official_closes") suspend fun clearPrices()
    @Query("DELETE FROM close_coverage") suspend fun clearCoverage()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun prices(rows: List<OfficialCloseRow>)
    @Insert suspend fun coverage(rows: List<CoverageRow>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun closeState(row: CloseStateRow)
    @Query("SELECT value FROM ledger_version WHERE id=1") fun revisions(): Flow<Long?>
    @Query("DELETE FROM accounts") suspend fun clearAccounts()
    @Query("DELETE FROM categories") suspend fun clearCategories()
    @Query("DELETE FROM transactions WHERE id IN (:ids)") suspend fun deleteTransactions(ids: List<String>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveTransactions(rows: List<TransactionRow>)
    @Query("DELETE FROM ledger_investments WHERE id >= :size") suspend fun trimInvestments(size: Int)
    @Query("DELETE FROM transactions") suspend fun clearTransactions()
    @Query("DELETE FROM favorites") suspend fun clearFavorites()
    @Insert suspend fun insertAccounts(rows: List<AccountRow>)
    @Insert suspend fun insertCategories(rows: List<CategoryRow>)
    @Insert suspend fun insertTransactions(rows: List<TransactionRow>)
    @Insert suspend fun insertFavorites(rows: List<FavoriteRow>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun revision(value: Revision)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun preferences(value: LedgerPreferencesRow)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun planning(value: LedgerPlanningRow)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun trash(value: LedgerTrashRow)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun investments(values: List<LedgerInvestmentRow>)
}

@Database(entities = [AccountRow::class, CategoryRow::class, TransactionRow::class, FavoriteRow::class, Revision::class, LedgerPreferencesRow::class, LedgerPlanningRow::class, LedgerTrashRow::class, LedgerInvestmentRow::class, OfficialCloseRow::class, CoverageRow::class, CloseStateRow::class, UsCloseRow::class], version = 7, exportSchema = true)
abstract class FinanceDatabase : RoomDatabase() {
    abstract fun ledger(): LedgerDao
    companion object {
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS us_closes (symbol TEXT NOT NULL, date TEXT NOT NULL, priceUsdMinor INTEGER NOT NULL, usdTwdRate TEXT NOT NULL, rateDate TEXT NOT NULL, PRIMARY KEY(symbol, date))")
            }
        }
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Only add preferences. Existing account, transaction and opening-balance rows stay untouched.
                db.execSQL("CREATE TABLE IF NOT EXISTS ledger_preferences (id INTEGER NOT NULL, quickNames TEXT NOT NULL, PRIMARY KEY(id))")
            }
        }
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Planning is new metadata only. Do not rewrite any existing financial payload.
                db.execSQL("CREATE TABLE IF NOT EXISTS ledger_planning (id INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            }
        }
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Trash is separate metadata; preserve existing financial and planning payloads byte-for-byte.
                db.execSQL("CREATE TABLE IF NOT EXISTS ledger_trash (id INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            }
        }
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS ledger_investments (id INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))")
            }
        }
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS official_closes (symbol TEXT NOT NULL, date TEXT NOT NULL, priceMinor INTEGER NOT NULL, source TEXT NOT NULL, PRIMARY KEY(symbol, date))")
                db.execSQL("CREATE TABLE IF NOT EXISTS close_coverage (symbol TEXT NOT NULL, firstDay TEXT NOT NULL, lastDay TEXT NOT NULL, PRIMARY KEY(symbol, firstDay))")
                db.execSQL("CREATE TABLE IF NOT EXISTS close_state (id INTEGER NOT NULL, startedOn TEXT, deviceStart TEXT, generation INTEGER NOT NULL, PRIMARY KEY(id))")
            }
        }
    }
}

class LedgerRepository private constructor(context: Context) {
    private val db = Room.databaseBuilder(context.applicationContext, FinanceDatabase::class.java, "finance.db")
        .addMigrations(FinanceDatabase.MIGRATION_1_2, FinanceDatabase.MIGRATION_2_3, FinanceDatabase.MIGRATION_3_4, FinanceDatabase.MIGRATION_4_5, FinanceDatabase.MIGRATION_5_6, FinanceDatabase.MIGRATION_6_7).build()
    private val dao = db.ledger()
    val snapshots: Flow<LedgerSnapshot> = dao.revisions().map { snapshot() }
    suspend fun snapshot(): LedgerSnapshot = db.withTransaction {
        val current = read()
        val pruned = Trash.pruneExpired(current)
        if (pruned.trash != current.trash) {
            // Reading for UI, reminders or backup must not rewrite financial rows just to expire trash.
            dao.trash(LedgerTrashRow(payload = LedgerJson.format.encodeToString(pruned.trash)))
            dao.revision(Revision(value = System.nanoTime()))
        }
        pruned
    }

    suspend fun pruneTrash(): LedgerSnapshot = snapshot()

    suspend fun activateClosingPrices(start: LocalDate) = db.withTransaction {
        val state = dao.closeState() ?: CloseStateRow()
        if (state.startedOn == null || state.deviceStart == null) {
            val deviceStart = state.deviceStart ?: start.toString()
            // Remember activation offline. An account-only backup has no portfolio history to start.
            val startedOn = state.startedOn ?: deviceStart.takeIf { readInvestments().any { it.kind == InvestmentKind.BUY } }
            val updated = state.copy(startedOn = startedOn, deviceStart = deviceStart)
            if (updated != state) dao.closeState(updated)
            if (startedOn != state.startedOn) dao.revision(Revision(value = System.nanoTime()))
        }
    }

    suspend fun pendingCloseRanges(through: LocalDate, usMarket: Boolean = false): List<CloseRange> = db.withTransaction {
        val state = dao.closeState() ?: return@withTransaction emptyList()
        val started = state.startedOn ?: state.deviceStart ?: return@withTransaction emptyList()
        val from = if (usMarket) through.minusYears(2).plusDays(1) else LocalDate.parse(started)
        ClosingPrices.pending(readInvestments(), from, through, readCoverage(), state.generation, usMarket)
    }

    suspend fun saveCloseRange(range: CloseRange, prices: List<OfficialClose>): Boolean =
        saveCloseRanges(listOf(range), prices)

    /** Apply a verified market response without replacing edits made during the network request. */
    suspend fun saveCloseRanges(ranges: List<CloseRange>, prices: List<OfficialClose>, usPrices: List<UsClose> = emptyList()): Boolean = db.withTransaction {
        val state = dao.closeState() ?: return@withTransaction false
        val start = state.startedOn ?: state.deviceStart ?: return@withTransaction false
        if (ranges.isEmpty() || ranges.any { it.generation != state.generation }) return@withTransaction false
        val usMarket = UsInvestments.validSymbol(ranges.first().symbol)
        require(ranges.all { UsInvestments.validSymbol(it.symbol) == usMarket }) { "市場不同，請分批更新" }
        val current = read()
        val checkFrom = if (usMarket) ranges.minOf { it.from } else LocalDate.parse(start)
        val pending = ClosingPrices.pending(current.investments, checkFrom, ranges.maxOf { it.through },
            current.closeHistory.coverage, state.generation, usMarket).groupBy { it.symbol }
        // Edits can move a trade to another date. Re-intersect requests with held, still-pending dates.
        val valid = ranges.flatMap { request ->
            pending[request.symbol].orEmpty().mapNotNull { p ->
                val first = maxOf(request.from, p.from)
                val last = minOf(request.through, p.through)
                if (first <= last) p.copy(from = first, through = last) else null
            }
        }
        if (valid.isEmpty()) return@withTransaction false
        val bySymbol = valid.groupBy { it.symbol }
        fun included(symbol: String, date: String) = bySymbol[symbol].orEmpty().any { date >= it.from.toString() && date <= it.through.toString() }
        val incoming = prices.filter { included(it.symbol, it.date) }
        val incomingUs = usPrices.filter { included(it.symbol, it.date) }
        val history = CloseHistory(start, current.closeHistory.prices + incoming,
            ClosingPrices.mergeCoverage(current.closeHistory.coverage, valid), current.closeHistory.usPrices + incomingUs)
        validate(current.copy(closeHistory = history))
        dao.prices(incoming.map { it.row() })
        dao.usPrices(incomingUs.map { it.row() })
        storeCoverage(history.coverage)
        if (state.startedOn == null) dao.closeState(state.copy(startedOn = start))
        dao.revision(Revision(value = System.nanoTime()))
        true
    }

    suspend fun mutate(transform: (LedgerSnapshot) -> LedgerSnapshot) = db.withTransaction {
        val now = Instant.now()
        val stored = read()
        val current = Trash.pruneExpired(stored, now)
        val updated = transform(current).currentFormat().copy(exportedAt = now.toString())
        validate(updated)
        if (current.closeHistory != updated.closeHistory) writeCloseHistory(updated.closeHistory)
        writeChanges(stored, Trash.pruneExpired(updated, now))
    }

    suspend fun replace(snapshot: LedgerSnapshot, requireEmpty: Boolean, expectedCurrent: LedgerSnapshot? = null, beforeReplace: ((LedgerSnapshot) -> Unit)? = null) = db.withTransaction {
        validate(snapshot)
        val now = Instant.now()
        val normalized = Trash.pruneExpired(snapshot.currentFormat(), now)
        val current = Trash.pruneExpired(read(), now)
        if (requireEmpty) require(current.transactions.isEmpty() && current.trash.isEmpty() && current.investments.isEmpty()) { "已有交易或投資紀錄，請使用備份還原以免覆蓋帳本" }
        if (expectedCurrent != null) require(SnapshotChecks.compare(Trash.pruneExpired(expectedCurrent, now), current).isEmpty()) { "預覽後帳本已變更，請重新預覽再確認" }
        beforeReplace?.invoke(current)
        writeCloseHistory(normalized.closeHistory)
        write(normalized)
        val differences = SnapshotChecks.compare(normalized, read())
        check(differences.isEmpty()) { "匯入讀回核對失敗，已取消：${differences.take(3).joinToString()}" }
    }

    private fun validate(snapshot: LedgerSnapshot) {
        val errors = Ledger.validate(snapshot)
        require(errors.isEmpty()) { errors.take(5).joinToString("\n") }
        require(LedgerJson.format.encodeToString(snapshot).toByteArray(Charsets.UTF_8).size <= BackupCrypto.MAX_PLAINTEXT_BYTES) { "帳本超過可完整備份的 8 MiB 上限，未變更資料" }
    }
    private suspend fun read() = LedgerSnapshot(
        accounts = dao.accounts().map { LedgerJson.format.decodeFromString<Account>(it.payload) },
        categories = dao.categories().map { LedgerJson.format.decodeFromString<Category>(it.payload) },
        transactions = dao.transactions().map { LedgerJson.format.decodeFromString<Transaction>(it.payload) },
        favorites = dao.favorites().map { LedgerJson.format.decodeFromString<Favorite>(it.payload) },
        quickNames = dao.preferences()?.let { LedgerJson.format.decodeFromString<List<String>>(it.quickNames) } ?: listOf("吃", "飲料"),
        planning = readPlanning(),
        trash = dao.trash()?.let { LedgerJson.format.decodeFromString<List<DeletedTransaction>>(it.payload) } ?: emptyList(),
        investments = readInvestments(),
        closeHistory = CloseHistory(dao.closeState()?.startedOn, dao.prices().map {
            OfficialClose(it.symbol, it.date, it.priceMinor, CloseMarket.valueOf(it.source))
        }, readCoverage(), dao.usPrices().map { UsClose(it.symbol, it.date, it.priceUsdMinor, it.usdTwdRate, it.rateDate) })
    )
    /** Large account checks can exceed an Android CursorWindow. Decode UTF-8 after rejoining the byte chunks. */
    private suspend fun readPlanning(): PlanningData {
        val chunkSize = 256 * 1024
        var chunk = dao.planningChunk(1, chunkSize) ?: return PlanningData()
        val json = if (chunk.size < chunkSize) chunk.toString(Charsets.UTF_8) else {
            val bytes = ByteArrayOutputStream()
            while (true) {
                bytes.write(chunk)
                if (chunk.size < chunkSize) break
                chunk = checkNotNull(dao.planningChunk(bytes.size() + 1, chunkSize))
            }
            bytes.toString("UTF-8")
        }
        return LedgerJson.format.decodeFromString<PlanningData>(json)
    }

    private suspend fun readInvestments() = dao.investments().map { LedgerJson.format.decodeFromString<InvestmentEvent>(it.payload) }
    private suspend fun readCoverage() = dao.coverage().map { CloseCoverage(it.symbol, it.firstDay, it.lastDay) }
    private fun OfficialClose.row() = OfficialCloseRow(symbol, date, priceMinor, source.name)
    private fun UsClose.row() = UsCloseRow(symbol, date, priceUsdMinor, usdTwdRate, rateDate)
    private suspend fun storeCoverage(coverage: List<CloseCoverage>) {
        dao.clearCoverage()
        dao.coverage(coverage.map { CoverageRow(it.symbol, it.from, it.through) })
    }
    private suspend fun writeCloseHistory(history: CloseHistory) {
        val old = dao.closeState() ?: CloseStateRow()
        dao.clearPrices()
        dao.prices(history.prices.map { it.row() })
        dao.clearUsPrices()
        dao.usPrices(history.usPrices.map { it.row() })
        storeCoverage(history.coverage)
        dao.closeState(old.copy(startedOn = history.startedOn, generation = old.generation + 1))
    }
    /** Called inside the same Room transaction as validation. Preserve rowid ordering on ordered lists. */
    private suspend fun writeChanges(before: LedgerSnapshot, after: LedgerSnapshot) {
        if (before.transactions != after.transactions) {
            val previous = before.transactions.associateBy { it.id }.toMutableMap()
            val changed = after.transactions.filter { previous.remove(it.id) != it }
            previous.keys.chunked(500).forEach { dao.deleteTransactions(it) }
            if (changed.isNotEmpty()) dao.saveTransactions(changed.map {
                TransactionRow(it.id, it.date, LedgerJson.format.encodeToString(it))
            })
        }
        if (before.accounts != after.accounts) {
            dao.clearAccounts()
            dao.insertAccounts(after.accounts.map { AccountRow(it.id, LedgerJson.format.encodeToString(it)) })
        }
        if (before.categories != after.categories) {
            dao.clearCategories()
            dao.insertCategories(after.categories.map { CategoryRow(it.id, LedgerJson.format.encodeToString(it)) })
        }
        if (before.favorites != after.favorites) {
            dao.clearFavorites()
            dao.insertFavorites(after.favorites.map { FavoriteRow(it.id, LedgerJson.format.encodeToString(it)) })
        }
        if (before.quickNames != after.quickNames)
            dao.preferences(LedgerPreferencesRow(quickNames = LedgerJson.format.encodeToString(after.quickNames)))
        if (before.planning != after.planning)
            dao.planning(LedgerPlanningRow(payload = LedgerJson.format.encodeToString(after.planning)))
        if (before.trash != after.trash)
            dao.trash(LedgerTrashRow(payload = LedgerJson.format.encodeToString(after.trash)))
        if (before.investments != after.investments) {
            if (before.investments.size > after.investments.size) dao.trimInvestments(after.investments.size)
            val changed = after.investments.mapIndexedNotNull { index, event ->
                if (before.investments.getOrNull(index) == event) null
                else LedgerInvestmentRow(index, LedgerJson.format.encodeToString(event))
            }
            if (changed.isNotEmpty()) dao.investments(changed)
        }
        dao.revision(Revision(value = System.nanoTime()))
    }

    private suspend fun write(snapshot: LedgerSnapshot) {
        dao.clearTransactions(); dao.clearFavorites(); dao.clearAccounts(); dao.clearCategories()
        dao.insertAccounts(snapshot.accounts.map { AccountRow(it.id, LedgerJson.format.encodeToString(it)) })
        dao.insertCategories(snapshot.categories.map { CategoryRow(it.id, LedgerJson.format.encodeToString(it)) })
        dao.insertTransactions(snapshot.transactions.map { TransactionRow(it.id, it.date, LedgerJson.format.encodeToString(it)) })
        dao.insertFavorites(snapshot.favorites.map { FavoriteRow(it.id, LedgerJson.format.encodeToString(it)) })
        dao.preferences(LedgerPreferencesRow(quickNames = LedgerJson.format.encodeToString(snapshot.quickNames)))
        dao.planning(LedgerPlanningRow(payload = LedgerJson.format.encodeToString(snapshot.planning)))
        dao.trash(LedgerTrashRow(payload = LedgerJson.format.encodeToString(snapshot.trash)))
        // Store separate rows so a long history never needs to fit in one Android CursorWindow.
        dao.clearInvestments()
        dao.investments(snapshot.investments.mapIndexed { order, event ->
            LedgerInvestmentRow(order, LedgerJson.format.encodeToString(event))
        })
        dao.revision(Revision(value = System.nanoTime()))
    }
    companion object {
        @Volatile private var instance: LedgerRepository? = null
        fun get(context: Context): LedgerRepository = instance ?: synchronized(this) {
            instance ?: LedgerRepository(context).also { instance = it }
        }
    }
}
