package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import java.time.Instant

@Serializable enum class AccountKind { CASH, BANK, CREDIT }
@Serializable enum class TransactionType { INCOME, EXPENSE, TRANSFER, REPAYMENT, REFUND }
@Serializable data class Account(val id: String, val name: String, val kind: AccountKind, val openingMinor: Long = 0, val archived: Boolean = false)
@Serializable data class Category(val id: String, val major: String, val minor: String, val archived: Boolean = false)
@Serializable data class TransactionSplit(val id: String, val categoryId: String, val amountMinor: Long, val title: String = "")
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Transaction(
    val id: String, val date: String, val type: TransactionType, val title: String,
    val amountMinor: Long, val fromAccountId: String? = null, val toAccountId: String? = null,
    val categoryId: String? = null, val note: String = "", val currency: String = "TWD",
    val createdAt: String = Instant.now().toString(), val updatedAt: String = Instant.now().toString(),
    val source: Map<String, String> = emptyMap(),
    // Preserve the exact v3 encoded financial baseline for existing reconciliations.
    @EncodeDefault(EncodeDefault.Mode.NEVER) val splits: List<TransactionSplit> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val refundedTransactionId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val foreignCard: ForeignCardCharge? = null
)
@Serializable data class DeletedTransaction(val transaction: Transaction, val deletedAt: String, val groupId: String? = null, val restoreWithGroup: Boolean = true)
@Serializable data class Favorite(val id: String, val title: String, val type: TransactionType = TransactionType.EXPENSE, val amountMinor: Long? = null, val fromAccountId: String? = null, val toAccountId: String? = null, val categoryId: String? = null, val note: String = "")
@Serializable data class LedgerSnapshot(
    val schemaVersion: Int = CURRENT_LEDGER_VERSION, val exportedAt: String = Instant.now().toString(),
    val accounts: List<Account> = emptyList(), val categories: List<Category> = emptyList(),
    val transactions: List<Transaction> = emptyList(), val favorites: List<Favorite> = emptyList(),
    val quickNames: List<String> = listOf("吃", "飲料"),
    val planning: PlanningData = PlanningData(),
    val trash: List<DeletedTransaction> = emptyList(),
    val investments: List<InvestmentEvent> = emptyList(),
    val closeHistory: CloseHistory = CloseHistory()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable data class PlanningData(
    val rules: List<RecurringRule> = emptyList(),
    val occurrences: List<RecurringOccurrence> = emptyList(),
    val budgets: List<MonthlyBudget> = emptyList(),
    val goals: List<SavingsGoal> = emptyList(),
    val reconciliations: List<Reconciliation> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cardSetup: CardBillingSetup? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cardBills: List<CardBill> = emptyList()
)
@Serializable enum class RecurrenceFrequency { WEEKLY, MONTHLY, YEARLY }
@Serializable data class RecurringRule(
    val id: String, val title: String, val type: TransactionType, val amountMinor: Long,
    val accountId: String, val categoryId: String? = null, val startDate: String,
    val frequency: RecurrenceFrequency, val active: Boolean = true
)
@Serializable enum class OccurrenceStatus { CONFIRMED, SKIPPED, LINKED }
/** The fields the user verified, independent of later changes to the rule or transaction. */
@Serializable data class RecurringLink(
    val date: String, val accountId: String, val type: TransactionType, val amountMinor: Long
)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class RecurringOccurrence(
    val id: String, val ruleId: String, val dueDate: String,
    val status: OccurrenceStatus, val transactionId: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val link: RecurringLink? = null,
    // The old "already recorded, skip" action must not be relabelled as a waived payment.
    @EncodeDefault(EncodeDefault.Mode.NEVER) val exemptType: TransactionType? = null
)
@Serializable data class MonthlyBudget(val id: String, val month: String, val major: String? = null, val limitMinor: Long)
@Serializable data class SavingsGoal(
    val id: String, val name: String, val targetMinor: Long,
    val targetDate: String? = null, val allocatedMinor: Long = 0
)
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class Reconciliation(
    val id: String, val accountId: String, val checkedAt: String,
    val ledgerBalanceMinor: Long, val actualBalanceMinor: Long, val fingerprint: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val movements: List<CheckedMovement>? = null
)
data class DueOccurrence(val rule: RecurringRule, val dueDate: String)
data class BudgetProgress(val spentMinor: Long, val plannedMinor: Long, val remainingMinor: Long)

const val CURRENT_LEDGER_VERSION = 11

internal fun LedgerSnapshot.usesVersionEleven(): Boolean =
    planning.occurrences.any { it.status == OccurrenceStatus.LINKED || it.link != null || it.exemptType != null }

internal fun LedgerSnapshot.usesVersionTen(): Boolean =
    planning.cardSetup != null || planning.cardBills.isNotEmpty() ||
        transactions.any { it.foreignCard != null } || trash.any { it.transaction.foreignCard != null } ||
        closeHistory.usPrices.isNotEmpty() || closeHistory.coverage.any { UsInvestments.validSymbol(it.symbol) } ||
        investments.any { event -> event.us?.let { event.kind == InvestmentKind.DIVIDEND ||
            it.grossDividendUsdMinor != null || it.withholdingUsdMinor != null } == true }

/** Format upgrades add metadata only; existing financial rows are never rewritten. */
fun LedgerSnapshot.currentFormat(): LedgerSnapshot {
    require(schemaVersion in 1..CURRENT_LEDGER_VERSION) { "不支援的帳本格式版本：$schemaVersion" }
    require(schemaVersion >= 11 || !usesVersionEleven()) { "舊版帳本不可包含固定收支連結" }
    require(schemaVersion >= 10 || !usesVersionTen()) { "舊版帳本不可包含新版信用卡與美股資料" }
    require(schemaVersion >= 9 || investments.none { it.us != null } && planning.reconciliations.none { it.movements != null }) { "舊版帳本不可包含美股或對帳明細基準" }
    require(schemaVersion >= 8 || investments.none { it.autoSettlement }) { "舊版帳本不可指定自動交割日" }
    require(schemaVersion >= 7 || closeHistory == CloseHistory()) { "舊版帳本不可包含收盤價歷史" }
    require(schemaVersion >= 7 || investments.none { it.wholeDollarGross }) { "舊版帳本不可指定整元成交價金" }
    require(schemaVersion >= 6 || investments.isEmpty()) { "舊版帳本不可包含投資紀錄" }
    require(schemaVersion >= 3 || planning == PlanningData()) { "舊版帳本不可包含新版規劃資料" }
    require(schemaVersion >= 4 || (trash.isEmpty() && transactions.all { it.splits.isEmpty() })) { "舊版帳本不可包含垃圾桶或拆分資料" }
    require(schemaVersion >= 5 || (transactions + trash.map { it.transaction }).none { it.type == TransactionType.REFUND || it.refundedTransactionId != null } && trash.none { it.groupId != null || !it.restoreWithGroup }) { "舊版帳本不可包含退款資料" }
    return if (schemaVersion == CURRENT_LEDGER_VERSION) this else copy(schemaVersion = CURRENT_LEDGER_VERSION)
}
object LedgerJson { val format = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = false } }
