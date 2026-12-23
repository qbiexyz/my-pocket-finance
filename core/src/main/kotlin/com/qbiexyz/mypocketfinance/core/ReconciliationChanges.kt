package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.Serializable
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Serializable enum class MovementKind(val label: String) {
    OPENING("期初金額"), INCOME("收入"), EXPENSE("支出"), TRANSFER("轉帳"), REPAYMENT("繳卡費"), REFUND("退款"),
    BUY("買進交割"), SELL("賣出交割"), DIVIDEND("股息"), DEPOSIT("券商入金"), WITHDRAW("券商出金")
}

@Serializable data class CheckedMovement(val key: String, val kind: MovementKind, val date: String, val title: String, val amountMinor: Long)
enum class MovementChangeKind(val label: String) { ADDED("新增"), CHANGED("修改"), REMOVED("移除"), RECENT("近期紀錄") }
data class MovementChange(val kind: MovementChangeKind, val before: CheckedMovement?, val after: CheckedMovement?) {
    val entry: CheckedMovement get() = requireNotNull(after ?: before)
}

object ReconciliationChanges {
    private val taipei = ZoneId.of("Asia/Taipei")

    /** Only include entries posted through the selected date. Investment cash uses the date it entered the account. */
    fun capture(snapshot: LedgerSnapshot, accountId: String, today: LocalDate): List<CheckedMovement> {
        val account = snapshot.accounts.single { it.id == accountId }
        return buildList {
            add(CheckedMovement("opening", MovementKind.OPENING, "", "", account.openingMinor))
            val cutoff = today.toString()
            for (tx in snapshot.transactions) {
                if (tx.date > cutoff) continue
                if (tx.fromAccountId != accountId && tx.toAccountId != accountId) continue
                val kind = when (tx.type) {
                    TransactionType.INCOME -> MovementKind.INCOME
                    TransactionType.EXPENSE -> MovementKind.EXPENSE
                    TransactionType.TRANSFER -> MovementKind.TRANSFER
                    TransactionType.REPAYMENT -> MovementKind.REPAYMENT
                    TransactionType.REFUND -> MovementKind.REFUND
                }
                add(CheckedMovement("t:${tx.id}", kind, tx.date, tx.title, AccountLedger.change(account, tx)))
            }
            for (e in snapshot.investments) {
                if (e.bankAccountId != accountId || !posted(e, cutoff)) continue
                val kind = when (e.kind) {
                    InvestmentKind.BUY -> MovementKind.BUY
                    InvestmentKind.SELL -> MovementKind.SELL
                    InvestmentKind.DIVIDEND -> MovementKind.DIVIDEND
                    InvestmentKind.DEPOSIT -> MovementKind.DEPOSIT
                    InvestmentKind.WITHDRAW -> MovementKind.WITHDRAW
                    InvestmentKind.QUOTE -> continue
                }
                add(CheckedMovement("i:${e.id}", kind, e.cashDate, e.symbol, Investments.bankChange(e)))
            }
        }
    }

    internal fun posted(event: InvestmentEvent, cutoff: String) = event.cashDate <= cutoff &&
        !event.awaitingTwdSettlement

    /** Keep a self-consistent, bounded-to-one-check-per-account baseline in backups. */
    internal fun valid(record: Reconciliation): Boolean {
        val rows = record.movements ?: return true
        if (rows.count { it.kind == MovementKind.OPENING } != 1 || rows.map { it.key }.toSet().size != rows.size) return false
        if (rows.any {
            when (it.kind) {
                MovementKind.OPENING -> it.key != "opening" || it.date.isNotEmpty() || it.title.isNotEmpty()
                else -> {
                    val prefix = when (it.kind) {
                        MovementKind.BUY, MovementKind.SELL, MovementKind.DIVIDEND, MovementKind.DEPOSIT, MovementKind.WITHDRAW -> "i:"
                        else -> "t:"
                    }
                    !it.key.startsWith(prefix) || it.key.drop(2).isBlank() || !Investments.validDate(it.date)
                }
            }
        }) return false
        return rows.fold(BigInteger.ZERO) { balance, row -> balance + row.amountMinor.toBigInteger() } == record.ledgerBalanceMinor.toBigInteger()
    }

    fun since(snapshot: LedgerSnapshot, last: Reconciliation, today: LocalDate): List<MovementChange> {
        val current = capture(snapshot, last.accountId, today)
        val baseline = last.movements
        val changes = if (baseline == null) {
            if (Planning.fingerprint(snapshot, last.accountId, today) == last.fingerprint) return emptyList()
            val checked = Instant.parse(last.checkedAt)
            val cutoff = checked.atZone(taipei).toLocalDate().toString()
            fun newer(value: String) = runCatching { Instant.parse(value) > checked }.getOrDefault(false)
            val recent = snapshot.transactions.filter { newer(it.createdAt) || newer(it.updatedAt) }.mapTo(hashSetOf()) { "t:${it.id}" }
            current.filter { row -> row.key in recent || row.key.startsWith("i:") && row.date > cutoff }
                .map { MovementChange(MovementChangeKind.RECENT, null, it) }
        } else {
            val previous = baseline.associateBy { it.key }
            val live = current.associateBy { it.key }
            buildList {
                for ((key, row) in live) {
                    val old = previous[key]
                    if (row != old) add(MovementChange(if (old == null) MovementChangeKind.ADDED else MovementChangeKind.CHANGED, old, row))
                }
                for (old in baseline) if (old.key !in live) add(MovementChange(MovementChangeKind.REMOVED, old, null))
            }
        }
        return changes.sortedWith(compareByDescending<MovementChange> { it.entry.date }.thenBy { it.entry.key })
    }
}
