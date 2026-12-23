package com.qbiexyz.mypocketfinance.core

import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** Recoverable deletion retains the original financial row and its processing history. */
object Trash {
    private val retention = Duration.ofDays(30)

    fun delete(snapshot: LedgerSnapshot, transactionId: String, now: Instant = Instant.now()): LedgerSnapshot {
        requireValid(snapshot)
        val transaction = requireNotNull(snapshot.transactions.find { it.id == transactionId }) { "找不到要刪除的交易" }
        val group = if (transaction.type == TransactionType.EXPENSE && (snapshot.transactions + snapshot.trash.map { it.transaction }).any { it.refundedTransactionId == transaction.id }) transaction.id else null
        val entries = (snapshot.transactions + snapshot.trash.map { it.transaction }).filter {
            it.id == transactionId || group != null && it.refundedTransactionId == group
        }.map {
            val previous = snapshot.trash.find { entry -> entry.transaction.id == it.id }
            DeletedTransaction(it, previous?.deletedAt ?: now.toString(), group, previous == null)
        }
        val ids = entries.map { it.transaction.id }.toSet()
        val entry = entries.first()
        expiresAt(entry) // Reject an unrepresentable retention deadline before changing anything.
        return snapshot.currentFormat().copy(
            transactions = snapshot.transactions.filterNot { it.id in ids },
            trash = snapshot.trash.filterNot { it.transaction.id in ids } + entries
        ).also(::requireValid)
    }

    fun restore(snapshot: LedgerSnapshot, transactionId: String, now: Instant = Instant.now()): LedgerSnapshot {
        requireValid(snapshot)
        val entry = requireNotNull(snapshot.trash.find { it.transaction.id == transactionId }) { "垃圾桶中找不到此交易" }
        val entries = if (entry.groupId == null) listOf(entry) else snapshot.trash.filter { it.groupId == entry.groupId }
        val ids = entries.map { it.transaction.id }.toSet()
        val restoring = if (entry.groupId == null) entries else entries.filter { it.restoreWithGroup }
        val retained = entries.filterNot { it in restoring }.map { it.copy(groupId = null, restoreWithGroup = true) }
        require(now < expiresAt(entry)) { "此交易已超過 30 天保留期限，無法還原" }
        require(snapshot.transactions.none { it.id == transactionId }) { "此交易已存在，無法重複還原" }
        return snapshot.currentFormat().copy(
            transactions = snapshot.transactions + restoring.map { it.transaction },
            trash = snapshot.trash.filterNot { it.transaction.id in ids } + retained
        ).also(::requireValid)
    }

    /** Do not let an old snackbar undo a different deletion of the same transaction. */
    fun undo(snapshot: LedgerSnapshot, deleted: DeletedTransaction, now: Instant = Instant.now()): LedgerSnapshot {
        require(snapshot.trash.any { it == deleted }) { "這筆刪除已變更，請到垃圾桶確認。" }
        return restore(snapshot, deleted.transaction.id, now)
    }

    /** Pure expiry removal: callers validate imports before pruning; no financial validation recursion. */
    fun pruneExpired(snapshot: LedgerSnapshot, now: Instant = Instant.now()): LedgerSnapshot {
        val retained = snapshot.trash.filter { now < expiresAt(it) }
        return if (retained.size == snapshot.trash.size) snapshot else snapshot.copy(trash = retained)
    }

    fun expiresAt(entry: DeletedTransaction): Instant = try {
        // ISO_OFFSET_DATE_TIME is strict: reject normalized 24:00 and leap-second inputs.
        OffsetDateTime.parse(entry.deletedAt, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().plus(retention)
    } catch (error: DateTimeException) {
        throw IllegalArgumentException("垃圾桶交易 ${entry.transaction.id} 的刪除時間或保留期限無效", error)
    } catch (error: ArithmeticException) {
        throw IllegalArgumentException("垃圾桶交易 ${entry.transaction.id} 的保留期限超出範圍", error)
    }

    private fun requireValid(snapshot: LedgerSnapshot) {
        val errors = Ledger.validate(snapshot)
        require(errors.isEmpty()) { errors.joinToString("\n") }
    }
}
