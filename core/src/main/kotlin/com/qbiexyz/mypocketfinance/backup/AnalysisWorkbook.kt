package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.*
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode.HALF_UP
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

/** A readable, as-of-date view of the ledger. Only explicitly selected fields leave the device. */
object AnalysisWorkbook {
    private val sheets = listOf("每月收支", "交易明細", "帳戶餘額", "投資持股與損益", "投資流水",
        "財務總覽", "待交割與資金預估", "淨資產歷史", "固定收支與預算", "資料說明")

    fun encode(snapshot: LedgerSnapshot, asOf: LocalDate, thresholdMinor: Long = CashForecast.DEFAULT_THRESHOLD_MINOR,
               defaultSettlementId: String? = null, generatedAt: Instant? = null): ByteArray {
        val balances = Ledger.balancesAsOf(snapshot, asOf)
        val portfolio = Investments.portfolio(snapshot, asOf)
        val transactions = snapshot.transactions.filter { it.date <= asOf.toString() }.sortedWith(transactionChronology)
        val byMonth = transactions.groupBy { YearMonth.parse(it.date.take(7)) }
        val monthly = byMonth.mapValues { LedgerInsights.totals(it.value) }
        val forecasts = CashForecast.days(snapshot, asOf, thresholdMinor = thresholdMinor, defaultSettlementId = defaultSettlementId)
            .groupBy { it.accountId }
        val pending = pendingSettlements(snapshot.investments, balances, asOf)
        val keys = WorkbookKeys()
        val accountKeys = snapshot.accounts.associate { it.id to keys.id("A", it.id) }
        return XlsxTables.encode(sheets, activeTab = sheets.indexOf("財務總覽")) {
            sheet(listOf("月份", "統計截至", "交易筆數", "收入 TWD", "原始支出 TWD", "退款 TWD", "淨支出 TWD", "收支結餘 TWD",
                "轉帳 TWD", "繳卡費 TWD", "儲蓄率", "日均淨支出 TWD", "統計天數", "較上月收入變化 TWD", "較上月淨支出變化 TWD")) {
                for ((month, totals) in monthly) {
                    val partial = month == YearMonth.from(asOf) && asOf < month.atEndOfMonth()
                    val days = if (partial) asOf.dayOfMonth else month.lengthOfMonth()
                    val prior = month.minusMonths(1)
                    val previous = if (partial) byMonth[prior]?.let { rows ->
                        val limit = prior.atDay(minOf(days, prior.lengthOfMonth())).toString()
                        LedgerInsights.totals(rows.filter { it.date <= limit })
                    } else monthly[prior]
                    row(month.toString(), asOf, totals.count, twd(totals.incomeMinor), twd(totals.grossExpenseMinor), twd(totals.refundMinor),
                        twd(totals.expenseMinor), twd(totals.netMinor), twd(totals.transferMinor), twd(totals.repaymentMinor),
                        ratio(totals.netMinor, totals.incomeMinor), WorkbookTwd(money(totals.expenseMinor).divide(days.toBigDecimal(), 8, HALF_UP)), days,
                        previous?.let { WorkbookTwd(money(totals.incomeMinor) - money(it.incomeMinor)) },
                        previous?.let { WorkbookTwd(money(totals.expenseMinor) - money(it.expenseMinor)) })
                }
            }
            val categories = snapshot.categories.associateBy { it.id }
            val accounts = snapshot.accounts.associate { it.id to it.name }
            val numbers = transactions.mapIndexed { index, transaction -> transaction.id to index + 1 }.toMap()
            sheet(listOf("交易序號", "日期", "類型", "項目名稱", "拆分項目", "大分類", "小分類", "付款帳戶", "收款帳戶",
                "項目金額 TWD", "收支影響 TWD", "原消費序號", "原幣", "整筆原幣金額", "外幣核對狀態",
                "交易識別碼", "項目識別碼", "項次", "整筆項目數", "原消費識別碼", "原項目識別碼", "付款帳戶識別碼",
                "收款帳戶識別碼", "指定帳單月份"), frozenColumns = 2) {
                for (tx in transactions) {
                    // Emit each portion once. The foreign-currency total belongs to the whole purchase.
                    val parts = tx.splits.ifEmpty { listOf(TransactionSplit("whole", tx.categoryId.orEmpty(), tx.amountMinor)) }
                    val key = keys.id("T", tx.id)
                    val parent = tx.refundedTransactionId?.let { keys.id("T", it) }
                    parts.forEachIndexed { index, part ->
                        val category = categories[part.categoryId]
                        val charge = tx.foreignCard?.takeIf { index == 0 }
                        val impact = when (tx.type) {
                            TransactionType.EXPENSE -> -part.amountMinor
                            TransactionType.INCOME, TransactionType.REFUND -> part.amountMinor
                            TransactionType.REPAYMENT, TransactionType.TRANSFER -> 0
                        }
                        row(numbers.getValue(tx.id), LocalDate.parse(tx.date), typeName(tx.type), tx.title, part.title,
                            category?.major, category?.minor, accounts[tx.fromAccountId], accounts[tx.toAccountId],
                            twd(part.amountMinor), twd(impact), numbers[tx.refundedTransactionId], charge?.currency,
                            money(charge?.originalMinor), charge?.let { if (it.confirmed) "已核對" else "估算" },
                            key, keys.id("P", key + part.id), index + 1, parts.size, parent, parent?.let { keys.id("P", it + part.id) },
                            accountKeys[tx.fromAccountId], accountKeys[tx.toAccountId], tx.foreignCard?.statementMonth)
                    }
                }
            }
            sheet(listOf("截至日期", "帳戶名稱", "類型", "狀態", "現金或存款 TWD", "信用卡欠款 TWD", "帳戶識別碼",
                "已知待交割淨額 TWD", "待確認台幣筆數", "預估期已知淨收付 TWD", "預估期末餘額 TWD", "預估截至",
                "最低保守餘額日", "最低已知保守餘額 TWD", "已知資金缺口 TWD", "補至安全餘額共需 TWD",
                "逾期固定支出筆數", "逾期固定支出 TWD", "若逾期仍應付缺口 TWD"), frozenColumns = 2) {
                val unresolved = snapshot.investments.filter { it.date <= asOf.toString() && it.awaitingTwdSettlement }
                    .groupingBy { it.bankAccountId }.eachCount()
                for (account in LedgerInsights.preferredAccounts(snapshot.accounts)) {
                    val balance = twd(balances.getValue(account.id))
                    val credit = account.kind == AccountKind.CREDIT
                    val bank = account.kind == AccountKind.BANK
                    val days = forecasts[account.id]
                    val low = days?.minByOrNull { it.conservativeMinor }
                    val unsettled = if (bank) pending[account.id].orEmpty().sumOf { it.netMinor } else null
                    val type = when (account.kind) {
                        AccountKind.CASH -> "現金"
                        AccountKind.BANK -> "銀行"
                        AccountKind.CREDIT -> "信用卡"
                    }
                    row(asOf, account.name, type, if (account.archived) "封存" else "使用中",
                        balance.takeUnless { credit }, balance.takeIf { credit }, accountKeys[account.id],
                        twd(unsettled), if (bank) unresolved[account.id] ?: 0 else null,
                        twd(days?.sumOf { it.netMinor }), twd(days?.lastOrNull()?.balanceMinor), days?.lastOrNull()?.date,
                        low?.date, twd(low?.conservativeMinor), twd(low?.knownGapMinor), twd(low?.safetyGapMinor),
                        low?.overdue?.count, twd(low?.overdue?.amountMinor), twd(low?.overdueGapMinor))
                }
                if (portfolio.brokerCashMinor != 0L) row(asOf, "券商現金", "券商現金", null, twd(portfolio.brokerCashMinor),
                    null, "BROKER", null, null, null, null, null, null, null, null, null, null, null, null)
            }
            sheet(listOf("截至日期", "市場", "代號", "名稱", "持有股數", "持股成本 TWD", "估計市值 TWD", "未實現損益 TWD",
                "已實現損益 TWD", "實收股息 TWD", "含息總損益 TWD", "估值幣別", "估值單價", "估值日期", "估值來源",
                "USD/TWD 匯率", "匯率日期", "股價損益 USD", "待確認台幣交割筆數", "持股成交均價（原幣）", "每股成本 TWD",
                "未實現報酬率", "持股比重", "累計買進股數", "累計賣出股數", "買進均價（原幣）", "賣出均價（原幣）"), frozenColumns = 3) {
                for (p in portfolio.positions.sortedBy { it.symbol }) {
                    val us = p.us
                    val stats = p.stats
                    row(asOf, if (us == null) "台股" else "美股", p.symbol, p.name, p.shares, twd(p.costMinor),
                        twd(p.marketValueMinor), twd(p.unrealizedMinor), twd(p.realizedMinor), twd(p.dividendsMinor),
                        twd(p.totalGainMinor), if (us == null) "TWD" else "USD", money(p.priceMinor ?: us?.priceUsdMinor),
                        p.priceDate?.let(LocalDate::parse), p.priceSource, us?.usdTwdRate?.toBigDecimal(),
                        us?.rateDate?.let(LocalDate::parse), money(us?.totalPriceGainUsdMinor), us?.pendingCount,
                        stats.avgPrice, stats.avgCostTwd, stats.returnPercent?.let { WorkbookRatio(it.movePointLeft(2)) },
                        if (p.shares > 0) ratio(p.marketValueMinor, portfolio.securitiesValueMinor) else null,
                        stats.boughtShares.toBigDecimal(), stats.soldShares.toBigDecimal(), stats.avgBuyPrice, stats.avgSellPrice)
                }
            }
            val names = portfolio.positions.associate { it.symbol to it.name }
            // An overdue or undated pending trade can appear on today's forecast. Preserve its real date separately.
            val forecastDates = buildMap {
                for (days in forecasts.values) for (day in days) for (item in day.items) {
                    if (item.kind == ForecastKind.INVESTMENT) put(item.sourceId, day.date)
                }
            }
            sheet(listOf("成交或入帳日", "類型", "市場", "代號", "名稱", "股數", "成交幣別", "成交單價", "成交價金（原幣）",
                "手續費 TWD", "交易稅 TWD", "收付帳戶", "交割或入帳日", "收付狀態", "帳戶收付 TWD（收＋付－）",
                "實收股息 TWD", "稅前股息 USD", "預扣稅 USD", "投資識別碼", "收付帳戶識別碼", "含費稅換算 TWD/USD",
                "收付日依據", "資金預估日期"), frozenColumns = 2) {
                // Stable sorting keeps the ledger's fill order on the same trading day.
                val through = asOf.toString()
                val events = snapshot.investments.asSequence().filter { it.kind != InvestmentKind.QUOTE && it.date <= through }
                for (e in events.sortedBy { it.date }) {
                    val kind = when (e.kind) {
                        InvestmentKind.BUY -> "買進"
                        InvestmentKind.SELL -> "賣出"
                        InvestmentKind.DIVIDEND -> "配息"
                        InvestmentKind.DEPOSIT -> "入金（銀行轉券商）"
                        InvestmentKind.WITHDRAW -> "出金（券商轉銀行）"
                        InvestmentKind.QUOTE -> continue
                    }
                    val trade = e.kind == InvestmentKind.BUY || e.kind == InvestmentKind.SELL
                    val domesticTrade = trade && e.us == null
                    val dividend = e.kind == InvestmentKind.DIVIDEND
                    val day = LocalDate.parse(e.date)
                    val cashDay = e.settlementDate?.let(LocalDate::parse) ?: day.takeUnless { e.awaitingTwdSettlement }
                    val status = when {
                        e.awaitingTwdSettlement -> "待確認台幣"
                        cashDay != null && cashDay > asOf -> "待交割"
                        else -> "已入帳"
                    }
                    val market = if (e.symbol.isEmpty()) null else if (e.us == null) "台股" else "美股"
                    val gross = if (trade) Investments.tradeGrossMinor(e) else null
                    val implied = e.us?.settledTwdMinor?.let { settlement ->
                        settlement.toBigDecimal().divide(requireNotNull(gross).toBigDecimal(), 6, HALF_UP)
                    }
                    val basis = when {
                        cashDay == null -> "待指定"
                        e.autoSettlement || e.awaitingTwdSettlement -> "預估"
                        e.settlementDate != null -> "指定日期"
                        else -> "當日"
                    }
                    row(day, kind, market, e.symbol, e.name.ifBlank { names[e.symbol].orEmpty() }, e.shares.takeIf { trade },
                        (if (e.us == null) "TWD" else "USD").takeIf { trade }, money(e.priceMinor.takeIf { trade }),
                        if (domesticTrade) twd(gross) else money(gross), twd(e.feeMinor.takeIf { domesticTrade }),
                        twd(e.taxMinor.takeIf { domesticTrade }), e.bankAccountId?.let(accounts::get) ?: "券商現金",
                        cashDay, status, if (e.awaitingTwdSettlement) null else twd(Investments.settlementMinor(e)),
                        twd(e.amountMinor.takeIf { dividend }), money(e.us?.grossDividendUsdMinor), money(e.us?.withholdingUsdMinor),
                        keys.id("I", e.id), accountKeys[e.bankAccountId] ?: "BROKER", implied, basis, forecastDates[e.id])
                }
            }
            AnalysisReports(snapshot, asOf, thresholdMinor, transactions, monthly, forecasts, accountKeys, keys, generatedAt).write(this)
        }
    }

    private fun typeName(type: TransactionType) = when (type) {
        TransactionType.INCOME -> "收入"
        TransactionType.EXPENSE -> "支出"
        TransactionType.TRANSFER -> "轉帳"
        TransactionType.REPAYMENT -> "繳卡費"
        TransactionType.REFUND -> "退款"
    }
}

internal fun money(minor: Long): BigDecimal = BigDecimal.valueOf(minor, 2)
internal fun money(minor: Long?): BigDecimal? = minor?.let { money(it) }
internal fun twd(minor: Long): WorkbookTwd = WorkbookTwd(money(minor))
internal fun twd(minor: Long?): WorkbookTwd? = minor?.let { twd(it) }
internal fun twd(minor: BigInteger?): WorkbookTwd? = minor?.let { WorkbookTwd(BigDecimal(it, 2)) }

internal fun ratio(numerator: Long?, denominator: Long?): WorkbookRatio? =
    if (numerator == null || denominator == null || denominator <= 0) null else
        WorkbookRatio(numerator.toBigDecimal().divide(denominator.toBigDecimal(), 8, HALF_UP))

/** Stable cross-sheet references survive backfills. Never write an imported source ID into the unencrypted file. */
internal class WorkbookKeys {
    private val digest = MessageDigest.getInstance("SHA-256")

    fun id(kind: String, raw: String): String {
        val bytes = digest.digest("MPF:$kind:$raw".toByteArray(Charsets.UTF_8))
        val digits = "0123456789abcdef"
        return buildString {
            append(kind)
            for (i in 0 until 12) {
                val n = bytes[i].toInt() and 255
                append(digits[n shr 4])
                append(digits[n and 15])
            }
        }
    }
}
