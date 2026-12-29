package com.qbiexyz.mypocketfinance.core

/** A stable ledger order, including imported records with identical timestamps. */
internal val transactionChronology = compareBy<Transaction> { it.date }.thenBy { it.createdAt }.thenBy { it.id }

object AccountLedger {
    /** Signed change in the displayed account balance, including credit accounts' outstanding debt. */
    internal fun change(account: Account, tx: Transaction): Long {
        val adds = when (tx.type) {
            TransactionType.INCOME -> true
            TransactionType.EXPENSE -> account.kind == AccountKind.CREDIT
            TransactionType.REFUND -> account.kind != AccountKind.CREDIT
            TransactionType.TRANSFER -> tx.toAccountId == account.id
            TransactionType.REPAYMENT -> false
        }
        return if (adds) tx.amountMinor else -tx.amountMinor
    }

    data class Balances(val transactions: Map<String, Long>, val investments: Map<String, Long>)

    fun balancesAfter(snapshot: LedgerSnapshot, accountId: String): Map<String, Long> =
        movementBalances(snapshot, accountId).transactions

    /** Keep same-day cash first, then transactions. Calculate before applying search and date filters. */
    fun movementBalances(snapshot: LedgerSnapshot, accountId: String): Balances {
        val account = requireNotNull(snapshot.accounts.find { it.id == accountId }) { "找不到帳戶" }
        val errors = Ledger.validate(snapshot)
        require(errors.isEmpty()) { errors.joinToString("\n") }
        val lines = AccountActivity.bankLines(snapshot.investments, accountId)
        val investmentBalances = linkedMapOf<String, Long>()
        var balance = account.openingMinor
        var next = 0
        fun postThrough(date: String) {
            while (next < lines.size && lines[next].date <= date) {
                val line = lines[next++]
                val net = line.netMinor ?: continue
                // One bank posting has one balance, even if several fills contributed.
                balance = (balance.toBigInteger() + net).toLongExactCompat()
                line.events.forEach { investmentBalances[it.id] = balance }
            }
        }
        return try {
            val transactions = snapshot.transactions.asSequence()
                .filter { it.fromAccountId == accountId || it.toAccountId == accountId }
                .sortedWith(transactionChronology)
                .associate { tx ->
                    postThrough(tx.date)
                    balance = Math.addExact(balance, change(account, tx))
                    tx.id to balance
                }
            postThrough("9999-12-31")
            Balances(transactions, investmentBalances)
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException("逐筆帳本餘額超出可顯示範圍", error)
        }
    }
}
