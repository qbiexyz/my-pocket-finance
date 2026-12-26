package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/** A read-only, finite query language. Model output never becomes SQL or executable code. */
@Serializable
data class AiQuery(
    val startDate: String,
    val endDate: String,
    val type: String,
    val accountIds: List<String> = emptyList(),
    val categoryIds: List<String> = emptyList(),
    val needsClarification: String = "",
    val amountMode: AmountMode = AmountMode.ANY,
    val amountValue: String = "",
    val amountEnd: String = ""
) {
    fun amountFilter() = TransactionAmount.parse(amountMode, amountValue, amountEnd)
}

/** Transactions stay on the device; only [AiLedger.catalog] and [AiLedger.summary] are API inputs. */
data class AiQueryResult(val query: AiQuery, val transactions: List<Transaction>, val totals: TransactionTotals)

object AiLedger {
    const val MAX_CONTEXT_BYTES = 32 * 1024
    const val MAX_SELECTIONS = 500
    private val allowedTypes = setOf("ALL", "INCOME", "EXPENSE", "TRANSFER", "REPAYMENT", "REFUND")

    fun validateQuery(snapshot: LedgerSnapshot, query: AiQuery) {
        require(query.needsClarification.length <= 300) { "AI 回傳的查詢說明過長，請縮短問題後再試。" }
        require(query.needsClarification.isBlank()) { "需要釐清：${query.needsClarification.trim()}" }
        val start = parseDate(query.startDate)
        val end = parseDate(query.endDate)
        require(start <= end) { "查詢起始日期不可晚於結束日期。" }
        validatePeriod(YearMonth.from(start), YearMonth.from(end))
        require(query.type in allowedTypes) { "AI 回傳不支援的交易類型，請重新描述問題。" }
        query.amountFilter()
        validateIds(query.accountIds, snapshot.accounts.map { it.id }.toSet(), "帳戶")
        validateIds(query.categoryIds, snapshot.categories.map { it.id }.toSet(), "分類")
        require(query.categoryIds.isEmpty() || query.type in setOf("EXPENSE", "REFUND")) {
            "分類查詢僅適用支出或退款，請確認要查詢的交易類型。"
        }
    }

    fun query(snapshot: LedgerSnapshot, query: AiQuery): AiQueryResult {
        validateQuery(snapshot, query)
        val filter = TransactionFilter(
            type = query.type.takeUnless { it == "ALL" }?.let(TransactionType::valueOf),
            accountIds = query.accountIds.toSet(), categoryIds = query.categoryIds.toSet(),
            amount = query.amountFilter(),
            period = MonthRange(YearMonth.from(parseDate(query.startDate)), YearMonth.from(parseDate(query.endDate)))
        )
        val rows = LedgerInsights.filter(snapshot, filter).filter { it.date in query.startDate..query.endDate }
        return AiQueryResult(query, rows, LedgerInsights.totals(snapshot, rows, filter))
    }

    /** An allowlist projection, not a redacted snapshot: opening balances and all rows are excluded. */
    fun catalog(snapshot: LedgerSnapshot): JsonObject = bounded(buildJsonObject {
        require(snapshot.accounts.size <= MAX_SELECTIONS && snapshot.categories.size <= MAX_SELECTIONS) {
            "帳戶或分類超過 AI 查帳可處理的數量，請使用一般交易篩選。"
        }
        putJsonArray("accounts") {
            snapshot.accounts.forEach { account -> add(buildJsonObject {
                put("id", account.id); put("name", account.name); put("kind", account.kind.name)
            }) }
        }
        putJsonArray("categories") {
            snapshot.categories.forEach { category -> add(buildJsonObject {
                put("id", category.id); put("major", category.major); put("minor", category.minor)
            }) }
        }
    })

    /** Financial data sent for interpretation is already calculated, complete and bounded. */
    fun summary(snapshot: LedgerSnapshot, period: MonthRange, today: LocalDate): JsonObject = exact {
        validatePeriod(period.start, period.end)
        val window = requireNotNull(period.postedWindow(today)) { "所選期間尚未開始，請選擇已入帳的日期。" }
        val rows = window.rows(snapshot)
        // Refunds and confirmed recurring items can reference transactions outside this window.
        // Validate the complete ledger, then aggregate only the selected rows.
        Ledger.validate(snapshot).firstOrNull()?.let { throw IllegalArgumentException(it) }
        val monthSummary = LedgerInsights.totals(rows)
        bounded(buildJsonObject {
            put("currency", "TWD")
            putJsonObject("period") {
                put("startMonth", period.start.toString()); put("endMonth", YearMonth.from(window.end).toString())
                put("startDate", window.start.toString()); put("endDate", window.end.toString())
            }
            put("transactionCount", rows.size)
            putJsonObject("totals") {
                put("income", money(monthSummary.incomeMinor)); put("grossExpense", money(monthSummary.grossExpenseMinor))
                put("refund", money(monthSummary.refundMinor)); put("netExpense", money(monthSummary.expenseMinor))
                put("balance", money(Math.subtractExact(monthSummary.incomeMinor, monthSummary.expenseMinor)))
            }
            put("categories", categorySummary(snapshot, rows))
            put("comparison", comparison(snapshot, MonthRange(period.start, YearMonth.from(window.end)), today))
            put("rules", "金額皆為新台幣元；支出含信用卡刷卡，退款沖減退款當期支出；轉帳與繳卡費不計收入或支出。分類為原始支出、退款及淨支出；筆數包括所選期間全部有效交易。只依提供數據解讀，不推測未提供的消費原因。")
        })
    }

    private data class CategoryMoney(val gross: Long = 0, val refund: Long = 0) {
        val net: Long get() = Math.subtractExact(gross, refund)
        operator fun plus(other: CategoryMoney) = CategoryMoney(Math.addExact(gross, other.gross), Math.addExact(refund, other.refund))
    }

    private fun amounts(rows: List<Transaction>): Map<String, CategoryMoney> {
        val result = linkedMapOf<String, CategoryMoney>()
        rows.filter { it.type in setOf(TransactionType.EXPENSE, TransactionType.REFUND) }.forEach { tx ->
            SplitTransactions.portions(tx).forEach { part ->
                val contribution = if (tx.type == TransactionType.REFUND) CategoryMoney(refund = part.amountMinor) else CategoryMoney(gross = part.amountMinor)
                result[part.categoryId] = (result[part.categoryId] ?: CategoryMoney()) + contribution
            }
        }
        return result
    }

    private fun categorySummary(snapshot: LedgerSnapshot, rows: List<Transaction>): JsonArray {
        val values = amounts(rows)
        return buildJsonArray {
            snapshot.categories.filter { it.id in values }.groupBy { it.major }.forEach { (major, children) ->
                val total = children.fold(CategoryMoney()) { sum, category -> sum + values.getValue(category.id) }
                add(buildJsonObject {
                    put("major", major); putAmounts(total)
                    putJsonArray("children") {
                        children.forEach { category -> add(buildJsonObject {
                            put("id", category.id); put("minor", category.minor); putAmounts(values.getValue(category.id))
                        }) }
                    }
                })
            }
        }
    }

    private fun JsonObjectBuilder.putAmounts(amounts: CategoryMoney) {
        put("grossExpense", money(amounts.gross)); put("refund", money(amounts.refund)); put("netExpense", money(amounts.net))
    }

    private fun comparison(snapshot: LedgerSnapshot, period: MonthRange, today: LocalDate): JsonElement {
        if (period.start != period.end) return JsonNull
        val comparison = LedgerInsights.comparison(snapshot, period.start.toString(), today)
        if (!comparison.previousAvailable) return JsonNull
        val previous = period.start.minusMonths(1)
        val currentEnd = period.start.atDay(comparison.elapsedDays)
        val previousEnd = if (comparison.partialMonth) previous.atDay(minOf(comparison.elapsedDays, previous.lengthOfMonth())) else previous.atEndOfMonth()
        val currentCategories = amounts(snapshot.transactions.filter { it.date in period.start.atDay(1).toString()..currentEnd.toString() })
        val previousCategories = amounts(snapshot.transactions.filter { it.date in previous.atDay(1).toString()..previousEnd.toString() })
        return buildJsonObject {
            put("mode", if (comparison.partialMonth) "sameElapsedDays" else "fullMonth")
            put("currentStartDate", period.start.atDay(1).toString()); put("currentEndDate", currentEnd.toString())
            put("previousStartDate", previous.atDay(1).toString()); put("previousEndDate", previousEnd.toString())
            put("currentIncome", money(comparison.current.incomeMinor)); put("previousIncome", money(comparison.previous.incomeMinor))
            put("incomeChange", money(comparison.incomeChangeMinor))
            put("currentNetExpense", money(comparison.current.expenseMinor)); put("previousNetExpense", money(comparison.previous.expenseMinor))
            put("netExpenseChange", money(comparison.expenseChangeMinor))
            putJsonArray("categories") {
                snapshot.categories.filter { it.id in currentCategories || it.id in previousCategories }.groupBy { it.major }.forEach { (major, children) ->
                    val current = children.fold(CategoryMoney()) { sum, category -> sum + (currentCategories[category.id] ?: CategoryMoney()) }
                    val prior = children.fold(CategoryMoney()) { sum, category -> sum + (previousCategories[category.id] ?: CategoryMoney()) }
                    add(buildJsonObject {
                        put("major", major); put("currentNetExpense", money(current.net)); put("previousNetExpense", money(prior.net))
                        put("netExpenseChange", money(Math.subtractExact(current.net, prior.net)))
                    })
                }
            }
        }
    }

    private fun validateIds(ids: List<String>, existing: Set<String>, label: String) {
        require(ids.size <= MAX_SELECTIONS && ids.distinct().size == ids.size) { "AI 回傳的${label}條件過多或重複，請重新描述問題。" }
        require(ids.all { it in existing }) { "AI 選取的${label}不存在，請重新描述問題。" }
    }

    private fun parseDate(value: String): LocalDate {
        require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value)) { "AI 回傳的查詢日期無效，請指定明確日期。" }
        return runCatching { LocalDate.parse(value) }.getOrNull()?.takeIf { it.year in 1..9999 }
            ?: throw IllegalArgumentException("AI 回傳的查詢日期無效，請指定明確日期。")
    }

    private fun validatePeriod(start: YearMonth, end: YearMonth) {
        require(start <= end && ChronoUnit.MONTHS.between(start, end) < 1200) { "AI 查詢期間最多 1,200 個月，請縮小日期範圍。" }
    }

    private fun bounded(value: JsonObject): JsonObject {
        require(value.toString().toByteArray(Charsets.UTF_8).size <= MAX_CONTEXT_BYTES) {
            "AI 所需資料超過大小限制，請縮小期間或使用一般報表。"
        }
        return value
    }

    private fun money(minor: Long) = Ledger.formatAmount(minor)
    private inline fun <T> exact(block: () -> T): T = try { block() } catch (error: ArithmeticException) {
        throw IllegalArgumentException("加總超出可顯示的金額範圍，無法進行 AI 解讀。", error)
    }
}
