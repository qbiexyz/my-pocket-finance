package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.*
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Summary sheets use the app's valuation, forecast and planning rules. No forecast is posted to the ledger. */
internal class AnalysisReports(
    private val snapshot: LedgerSnapshot,
    private val asOf: LocalDate,
    private val thresholdMinor: Long,
    private val transactions: List<Transaction>,
    private val monthly: Map<YearMonth, TransactionTotals>,
    private val forecasts: Map<String, List<AccountForecastDay>>,
    private val accountKeys: Map<String, String>,
    private val keys: WorkbookKeys,
    private val generatedAt: Instant?
) {
    private val accounts = snapshot.accounts.associate { it.id to it.name }
    private val projection = PlanningProjection(snapshot)
    private val worth = MonthEndNetWorth.today(snapshot, asOf)
    private val generatedTime = generatedAt?.atZone(ZoneId.of("Asia/Taipei"))
        ?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

    fun write(tables: XlsxTables) = with(tables) {
        overview()
        funding()
        history()
        plans()
        dictionary()
    }

    private fun estimate(minor: BigInteger?) = money(minor)?.let(::WorkbookEstimate)

    private fun XlsxTables.overview() {
        val month = YearMonth.from(asOf)
        val totals = monthly[month] ?: LedgerInsights.totals(emptyList())
        val fixed = projection.fixedExpenses(month, asOf)
        val next = projection.fixedExpenses(month.plusMonths(1), asOf)
        sheet(listOf("指標", "金額 TWD", "截至日期", "說明")) {
            row("今日淨資產", estimate(worth.totalMinor), asOf, worth.explanation())
            row("存款與現金", money(worth.depositsMinor), asOf, "含封存帳戶，不含券商現金")
            row("券商現金", money(worth.brokerCashMinor), asOf, null)
            row("持股市值", money(worth.securitiesValueMinor), asOf, "依最近可用報價與匯率")
            row("信用卡欠款", money(worth.cardDebtMinor), asOf, "正數為負債，負數為溢繳")
            row("待交割淨額", money(worth.settlementsMinor), asOf, "全部已成交未入帳，收＋付－")
            row("本月收入", money(totals.incomeMinor), asOf, "不含投資流水")
            row("本月淨支出", money(totals.expenseMinor), asOf, "已扣除當月退款")
            row("本月結餘", money(totals.netMinor), asOf, "本月收入減淨支出")
            row("交割安全門檻", money(thresholdMinor), asOf, "適用預設交割戶與期間有交割的銀行")
            row("本月固定支出", money(fixed.totalMinor), asOf, "按到期月份，含相符待核對款")
            row("本月固定已支付", money(fixed.paidMinor), asOf, "已確認且交易仍在帳本")
            row("本月固定尚待支付", money(fixed.pendingMinor), asOf, "已排除疑似手填交易")
            row("本月固定相符待核對", money(fixed.possibleManualMinor), asOf, "可能已手填或預登，尚未核對")
            row("下月預計固定支出", money(next.totalMinor), asOf, "按下月實際排定期數")
            row("報表產生時間（台北）", null, asOf, generatedTime)
        }
    }

    private fun MonthEndWorth.explanation() = buildList {
        if (unknownSettlement) add("台幣交割待確認")
        if (missingQuotes.isNotEmpty()) add("缺估值或匯率 ${missingQuotes.joinToString()}")
        else if (estimatedFromTrade.isNotEmpty()) add("採成交價 ${estimatedFromTrade.joinToString()}")
    }.joinToString("、").ifEmpty { "估值完整" }

    private fun XlsxTables.funding() {
        sheet(listOf("預估日期", "帳戶名稱", "帳戶識別碼", "交割筆數", "當日待確認筆數",
            "已知交割淨額 TWD", "信用卡待扣 TWD", "固定收支 TWD", "其他預定收付 TWD",
            "當日已知淨收付 TWD", "預估餘額 TWD", "已知保守餘額 TWD", "交割安全門檻 TWD", "交割缺口 TWD", "狀態", "當日已列帳交割筆數", "已列帳交割淨額 TWD",
            "已知資金缺口 TWD", "補至安全餘額共需 TWD", "當日帳單暫抵繳款 TWD", "若待核對款仍應付缺口 TWD"),
            frozenColumns = 2) {
            for ((account, days) in forecasts) {
                for (day in days) {
                    val settlements = day.items.filter { it.isSettlement }
                    val payment = settlements.knownTotal()
                    val bills = day.items.filter { it.kind == ForecastKind.BILL }.knownTotal()
                    val fixed = day.items.filter { it.kind == ForecastKind.RECURRING }.knownTotal()
                    val other = day.netMinor - payment - bills - fixed
                    val state = when {
                        day.unknown && day.knownGapMinor.signum() > 0 -> "待確認 · 已知款項不足"
                        day.unknown -> "待確認"
                        day.conservativeMinor.signum() < 0 -> if (day.hasSettlement) "交割不足" else "資金不足"
                        day.possibleGapMinor.signum() > 0 -> "若仍應付則不足"
                        day.warnLow -> "餘額偏低"
                        !day.hasSettlement -> "無交割"
                        else -> "充足"
                    }
                    val gap = if (day.unknown || !day.hasSettlement) null else day.knownGapMinor
                    row(day.date, accounts[account], accountKeys[account], settlements.size, day.items.count { it.amountMinor == null },
                        money(payment), money(bills), money(fixed), money(other), money(day.netMinor),
                        money(day.balanceMinor), money(day.conservativeMinor), money(day.safetyMinor), money(gap), state, day.postedCount, money(day.postedNetMinor),
                        money(day.knownGapMinor), money(day.safetyGapMinor), money(day.items.sumOf { it.possibleCardPaymentMinor.toBigInteger() }),
                        money(day.possibleGapMinor))
                }
            }
        }
    }

    private fun List<ForecastItem>.knownTotal(): BigInteger = sumOf { (it.amountMinor ?: 0L).toBigInteger() }

    private fun XlsxTables.history() {
        sheet(listOf("月底", "淨資產 TWD", "存款與現金 TWD", "券商現金 TWD", "持股市值 TWD", "信用卡欠款 TWD",
            "待交割淨額 TWD", "淨資產月變化 TWD", "當月結餘 TWD", "投資與其他變化 TWD", "狀態說明")) {
            var previous: BigInteger? = null
            for (worth in MonthEndNetWorth.history(snapshot, asOf, 12)) {
                val net = (monthly[YearMonth.from(worth.date)]?.netMinor ?: 0L).toBigInteger()
                val change = previous?.let { prior -> worth.totalMinor?.minus(prior) }
                row(worth.date, estimate(worth.totalMinor), money(worth.depositsMinor), money(worth.brokerCashMinor),
                    money(worth.securitiesValueMinor), money(worth.cardDebtMinor), money(worth.settlementsMinor),
                    estimate(change), money(net), estimate(change?.minus(net)), worth.explanation())
                previous = worth.totalMinor
            }
        }
    }

    private fun XlsxTables.plans() {
        val planning = snapshot.planning
        val next = if (planning.rules.isEmpty()) emptyMap() else Planning.nextOccurrences(snapshot)
        val categories = snapshot.categories.associate { it.id to it.major }
        sheet(listOf("類型", "名稱", "狀態", "大分類", "帳戶名稱", "週期", "起始日", "下期待處理日", "每期金額 TWD",
            "預算月份", "預算額度 TWD", "已用淨額 TWD", "執行率", "預算剩餘 TWD", "當月未處理固定支出 TWD",
            "帳戶識別碼", "規劃識別碼", "含預登淨支出 TWD", "含預登剩餘 TWD", "固定支出相符待核對 TWD"), frozenColumns = 2) {
            for (rule in planning.rules) {
                val type = if (rule.type == TransactionType.INCOME) "固定收入" else "固定支出"
                val frequency = when (rule.frequency) {
                    RecurrenceFrequency.WEEKLY -> "每週"
                    RecurrenceFrequency.MONTHLY -> "每月"
                    RecurrenceFrequency.YEARLY -> "每年"
                }
                row(type, rule.title, if (rule.active) "啟用" else "暫停", categories[rule.categoryId],
                    accounts[rule.accountId], frequency, LocalDate.parse(rule.startDate), next[rule.id]?.let(LocalDate::parse),
                    money(rule.amountMinor), null, null, null, null, null, null, accountKeys[rule.accountId], keys.id("R", rule.id),
                    null, null, null)
            }
            for (budget in planning.budgets.sortedBy { it.month }) {
                val (p, full, manual) = projection.budget(budget, asOf)
                val type = if (budget.major == null) "總預算" else "分類預算"
                row(type, budget.major ?: "全部支出", if (p.remainingMinor < 0) "超支" else "額度內",
                    budget.major, null, null, null, null, null, budget.month, money(budget.limitMinor), money(p.spentMinor),
                    ratio(p.spentMinor, budget.limitMinor), money(p.remainingMinor), money(p.plannedMinor), null, keys.id("B", budget.id),
                    money(full.spentMinor), money(full.remainingMinor), money(manual))
            }
        }
    }

    private fun XlsxTables.dictionary() {
        sheet(listOf("工作表或主題", "欄位與計算說明")) {
            row("統計截至", asOf.toString())
            row("有效交易筆數", transactions.size)
            row("有效明細列數", transactions.sumOf { maxOf(1, it.splits.size) })
            row("格式版本", "分析表 3，帳本格式 ${snapshot.schemaVersion}。金額依欄名標示幣別，未註明時為新台幣。")
            row("報表產生時間（台北）", generatedTime)
            row("資料品質", "以下為統計截至日仍待核對的紀錄，項目可能重疊。")
            row("待確認美股台幣收付筆數", snapshot.investments.count { it.date <= asOf.toString() && it.awaitingTwdSettlement })
            row("缺估值或匯率持股檔數", worth.missingQuotes.size)
            row("以成交價估值持股檔數", worth.estimatedFromTrade.size)
            row("尚未核對外幣刷卡筆數", transactions.count { it.foreignCard?.confirmed == false })
            row("尚未核對帳單筆數", snapshot.planning.cardBills.count { !it.confirmed && it.closeDate <= asOf.toString() })
            row("已核銷後繳款異動帳單筆數", snapshot.planning.cardBills.count { it.confirmed && !CardStatements.paymentsIntact(snapshot, it) })
            row("待核對帳戶數", snapshot.accounts.count { account ->
                val last = snapshot.planning.reconciliations.filter { it.accountId == account.id }.maxByOrNull { it.checkedAt }
                last == null || last.actualBalanceMinor != last.ledgerBalanceMinor || last.fingerprint != Planning.fingerprint(snapshot, account.id, asOf)
            })
            row("範圍", "截至當日的有效帳務。預登另計於資金預估及規劃中的含預登欄位。")
            row("空白與零", "空白為不適用、待確認或資料不足。零代表已知數值。比率以小數保存。")
            row("識別碼", "跨表、跨日使用識別碼關聯。交易序號只在此份檔案有效。")
            row("財務總覽", "淨資產＝存款與現金＋券商現金＋持股市值－信用卡欠款＋待交割淨額。")
            row("每月收支", "有交易的月份各一列。結餘＝收入－原始支出＋退款。轉帳、繳卡費與投資不計入。")
            row("儲蓄率與日均", "儲蓄率＝結餘÷收入，無收入留白。日均＝淨支出÷該月已過日曆天數。")
            row("月變化", "本月尚未結束時與上月同期比較。上月無交易資料時變化留白。")
            row("交易明細", "每項一列。筆數按交易識別碼去重，結餘加總收支影響。整筆原幣金額只列於首項。")
            row("退款", "退款在退款日沖減支出。原項目識別碼連回原消費項目，勿再回扣一次。")
            row("帳戶餘額", "一個帳戶一列。未入帳交割不影響今日餘額。已知待交割淨額不受七日預估期限制。")
            row("投資持股與損益", "每檔一列。持股以成交日為準，含未交割。成交均價採移動加權，清倉重算。")
            row("持股成本", "台幣成本含費稅。原幣成交均價不含費稅。歷來買賣均價依各次成交股數加權。")
            row("報酬與比重", "未實現報酬率＝未實現損益÷持股成本。持股比重以全部持股市值為分母。")
            row("投資流水", "每次成交或收付一列，收正付負。入出金以銀行為準。已入帳收付已含在餘額內。")
            row("美股收付", "台幣實收付已含費稅。含費稅換算為實收付絕對值÷美元成交價金，非估值匯率。")
            row("待交割與資金預估", "今日起至七天後，每個銀行每日一列。按帳戶及日期比對投資流水，無須重複扣款。")
            row("資金預估日期", "用收付帳戶識別碼和資金預估日期對應每日預估。過期或未定日的待確認款暫列今日。")
            row("保守餘額", "只納入已成交的交割入款，已列帳交割已含在帳戶餘額內，不可再加總。交割缺口為不足本金，不包含安全門檻。")
            row("補至安全餘額", "僅適用預設交割戶及期間有交割的銀行。金額已含已知缺口，不能再次加上缺口。")
            row("待核對款", "帳單暫抵相符的已記及預登繳款。若暫抵不屬本期且逾期固定支出仍須支付，另列假設缺口，不影響帳面金額。")
            row("最低保守餘額", "每家銀行從今日至七日後，取最低已知保守餘額及首次發生日。金額未知的交割未計入。")
            row("待確認", "有未定金額時，已知金額僅供參考。預估餘額留白，請核對券商與銀行。")
            row("淨資產歷史", "至多十二個已結束月底。缺收盤價、匯率或交割款時留白，不跨缺漏月份算變化。")
            row("投資與其他變化", "淨資產月變化扣除當月結餘的差額，可能含匯率與估值變動。")
            row("固定收支與預算", "每條規則或預算一列。總預算涵蓋分類預算，不可相加。執行率＝已用淨額÷額度。")
            row("隱私與還原", "此檔未加密，僅供分析。備註、已刪除交易與憑證未匯出。完整還原請使用帳本 ZIP。")
        }
    }
}
