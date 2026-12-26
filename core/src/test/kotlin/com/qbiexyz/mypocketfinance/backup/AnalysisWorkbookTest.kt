package com.qbiexyz.mypocketfinance.backup

import com.qbiexyz.mypocketfinance.core.*
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import kotlin.test.*

class AnalysisWorkbookTest {
    private val asOf = LocalDate.parse("2026-02-01")
    private val bank = Account("bank-private-id", "存款", AccountKind.BANK, 100000)
    private val cash = Account("cash-private-id", "皮夾", AccountKind.CASH, 10000)
    private val credit = Account("card-private-id", "信用卡", AccountKind.CREDIT)

    @Test fun netWorthShowsWholeDollarsWithExactValuesInTheWorkbook() {
        val ledger = LedgerSnapshot(accounts = listOf(bank), transactions = listOf(
            Transaction("salary", "2026-01-20", TransactionType.INCOME, "薪資", 56L, toAccountId = bank.id)))
        val files = unzip(AnalysisWorkbook.encode(ledger, asOf))
        val overview = files.getValue("xl/worksheets/sheet6.xml")
        val history = files.getValue("xl/worksheets/sheet8.xml")
        assertContains(overview, """<c r="B2" s="6"><v>1000.56</v></c>""")
        assertContains(overview, """<c r="B3" s="6"><v>1000.56</v></c>""")
        assertContains(history, """<c r="B2" s="6"><v>1000.56</v></c>""")
        assertContains(files.getValue("xl/styles.xml"), """<xf numFmtId="3"""")
    }

    @Test fun reportKeepsKnownShortfallVisibleWhenSettlementAndValuationAreUnresolved() {
        val pending = InvestmentEvent("us", asOf.toString(), InvestmentKind.BUY, "VOO", shares = 1,
            priceMinor = 50_000L, bankAccountId = bank.id, us = UsTradeDetails())
        val debit = InvestmentEvent("buy", asOf.toString(), InvestmentKind.BUY, "0050", shares = 10,
            priceMinor = 12_000L, bankAccountId = bank.id)
        val ledger = LedgerSnapshot(accounts = listOf(bank), investments = listOf(pending, debit))
        val files = unzip(AnalysisWorkbook.encode(ledger, asOf, generatedAt = java.time.Instant.parse("2026-02-01T03:04:05Z")))
        val report = cells(files, 10)
        fun fact(label: String): String? {
            val row = report.entries.single { it.key.startsWith("A") && it.value == label }.key.drop(1)
            return report["B$row"]
        }
        assertEquals("2026-02-01 11:04:05", fact("報表產生時間（台北）"))
        assertEquals("1", fact("待確認美股台幣收付筆數"))
        assertEquals("1", fact("缺估值或匯率持股檔數"))
        assertEquals("1", fact("待核對帳戶數"))
        val day = cells(files, 7)
        assertNull(day["K2"])
        assertNull(day["N2"])
        assertEquals("待確認 · 已知款項不足", day["O2"])
        assertEquals("200.00", day["R2"])
        assertEquals("5200.00", day["S2"])
        val balance = cells(files, 3)
        assertEquals(day["A2"], balance["M2"])
        assertEquals("-200.00", balance["N2"])
        assertEquals(day["R2"], balance["O2"])
        assertEquals(day["S2"], balance["P2"])
    }

    @Test fun dailySpendingDoesNotRoundToCentsBeforeExcelDisplaysWholeDollars() {
        val meal = Category("meal", "飲食", "午餐")
        val expense = Transaction("e", "2026-02-01", TransactionType.EXPENSE, "餐點", 2_099L,
            fromAccountId = bank.id, categoryId = meal.id)
        val ledger = LedgerSnapshot(accounts = listOf(bank), categories = listOf(meal), transactions = listOf(expense))
        val files = unzip(AnalysisWorkbook.encode(ledger, asOf.plusDays(1)))
        val monthly = files.getValue("xl/worksheets/sheet1.xml")
        assertContains(monthly, """<c r="G2" s="6"><v>20.99</v></c>""")
        assertContains(monthly, """<c r="L2" s="6"><v>10.49500000</v></c>""")
    }

    @Test fun splitRefundAndTransfersMatchMonthlyTotalsWithoutLeakingPrivateFields() {
        val meal = Category("meal-private-id", "飲食", "午餐")
        val drink = Category("drink-private-id", "飲食", "飲料")
        val expense = Transaction("expense-private-id", "2026-01-20", TransactionType.EXPENSE, "=1+1<&🌱", 2450,
            fromAccountId = credit.id, note = "秘密備註", source = mapOf("raw" to "私有來源"),
            splits = listOf(TransactionSplit("p1", meal.id, 1000, "餐"), TransactionSplit("p2", drink.id, 1450, "飲品")),
            foreignCard = ForeignCardCharge("JPY", 10000))
        val refund = Transaction("refund", "2026-02-01", TransactionType.REFUND, "退飲品", 450, toAccountId = credit.id,
            splits = listOf(expense.splits.last().copy(amountMinor = 450)), refundedTransactionId = expense.id)
        val salary = Transaction("pay", "2026-01-02", TransactionType.INCOME, "收入", 20000, toAccountId = bank.id)
        val transfer = Transaction("transfer", "2026-01-25", TransactionType.TRANSFER, "領錢", 1000, bank.id, cash.id)
        val repayment = Transaction("repay", "2026-01-26", TransactionType.REPAYMENT, "還款", 1000, bank.id, credit.id)
        val book = LedgerSnapshot(accounts = listOf(bank, cash, credit), categories = listOf(meal, drink),
            transactions = listOf(expense, refund, salary, transfer, repayment, salary.copy(id = "f", title = "未來交易", date = "2026-02-02")),
            trash = listOf(DeletedTransaction(salary.copy(id = "disposed", title = "垃圾桶交易"), "2026-01-22T12:00:00Z")))
        val files = unzip(AnalysisWorkbook.encode(book, asOf))
        val monthly = cells(files, 1)
        assertEquals(listOf("4", "200.00", "24.50", "0.00", "24.50", "175.50", "10.00", "10.00"),
            ('C'..'J').map { monthly["${it}2"] })
        assertEquals("-4.50", monthly["G3"])
        assertEquals("4.50", monthly["H3"])
        assertEquals("0.87750000", monthly["K2"])
        assertEquals("0.79032258", monthly["L2"])
        assertNull(monthly["K3"])
        assertEquals("-4.50000000", monthly["L3"])
        assertEquals("1", monthly["M3"])
        assertEquals("0.00", monthly["N3"]) // January 1 only, not the later salary
        assertEquals("-4.50", monthly["O3"])
        val txs = cells(files, 2)
        assertEquals("=1+1<&🌱", txs["D3"])
        assertEquals(listOf("10.00", "14.50"), listOf(txs["J3"], txs["J4"]))
        assertEquals(txs["A3"], txs["A4"])
        assertEquals("JPY", txs["M3"])
        assertNull(txs["N4"])
        assertEquals(txs["A3"], txs["L7"])
        assertNotNull(txs["P3"])
        assertEquals(txs["P3"], txs["P4"])
        assertNotEquals(txs["Q3"], txs["Q4"])
        assertEquals("2", txs["R4"])
        assertEquals("2", txs["S4"])
        assertEquals(txs["P3"], txs["T7"])
        assertEquals(txs["Q4"], txs["U7"])
        val revised = book.copy(transactions = book.transactions + salary.copy(id = "earlier", date = "2026-01-01"))
        val backfilled = cells(unzip(AnalysisWorkbook.encode(revised, asOf)), 2)
        assertEquals(txs["P3"], backfilled["P4"])
        assertEquals(txs["Q4"], backfilled["U8"])
        assertEquals("5", cells(files, 10)["B3"])
        assertEquals("6", cells(files, 10)["B4"])
        assertEquals("4.50", txs["K7"])
        assertEquals("0.00", txs["K6"])
        val accounts = cells(files, 3)
        for ((row, balance) in (2..4).associateWith { accounts["B$it"] }) {
            when (balance) {
                "存款" -> assertEquals("1180.00", accounts["E$row"])
                "皮夾" -> assertEquals("110.00", accounts["E$row"])
                "信用卡" -> assertEquals("10.00", accounts["F$row"])
                else -> fail("未知帳戶")
            }
        }
        val xml = files.values.joinToString("")
        for (excluded in listOf("private-id", "私有來源", "秘密備註", "垃圾桶交易", "未來交易", "<f>")) assertFalse(excluded in xml)
    }

    @Test fun valuationsUseMarketCurrencySeparateQuoteDatesAndUnknownValuesStayBlank() {
        val events = listOf(
            InvestmentEvent("tw", "2026-01-05", InvestmentKind.BUY, "0050", "台灣50", 10, 10000, feeMinor = 100, bankAccountId = bank.id),
            InvestmentEvent("us", "2026-01-05", InvestmentKind.BUY, "NVDA", "輝達", 2, 15000, bankAccountId = bank.id, us = UsTradeDetails()),
            InvestmentEvent("twq", "2026-01-12", InvestmentKind.QUOTE, "0050", priceMinor = 15000)
        )
        val history = CloseHistory(startedOn = "2026-01-05",
            coverage = listOf(CloseCoverage("NVDA", "2026-01-13", "2026-01-13")),
            usPrices = listOf(UsClose("NVDA", "2026-01-13", 16000, "32.12345", "2026-01-12")))
        val files = unzip(AnalysisWorkbook.encode(LedgerSnapshot(accounts = listOf(bank), investments = events, closeHistory = history), asOf))
        val positions = cells(files, 4)
        assertEquals("0050", positions["C2"])
        assertEquals("499.00", positions["K2"])
        assertEquals("NVDA", positions["C3"])
        assertNull(positions["F3"])
        assertNull(positions["K3"])
        assertEquals("USD", positions["L3"])
        assertEquals("160.00", positions["M3"])
        assertEquals("32.12345", positions["P3"])
        assertEquals(1, positions.getValue("N3").toInt() - positions.getValue("Q3").toInt())
        assertEquals("20.00", positions["R3"])
        assertEquals("1", positions["S3"])
        assertEquals("10279.50", positions["G3"])
        assertEquals("100.0000", positions["T2"])
        assertEquals("100.1000", positions["U2"])
        assertEquals("0.4985", positions["V2"])
        assertEquals("2", positions["X3"])
        assertEquals("150.0000", positions["Z3"])
        assertNull(positions["U3"])
        assertNull(positions["V3"])
        assertEquals("賣出均價（原幣）", positions["AA1"])
        assertContains(files.getValue("xl/worksheets/sheet4.xml"), """autoFilter ref="A1:AA3"""")
        assertNull(cells(files, 6)["B2"])
        assertContains(cells(files, 6).getValue("D2"), "台幣交割待確認")
        assertEquals("待確認 · 已知款項不足", cells(files, 7)["O2"])
        assertNull(cells(files, 5)["M3"])
        assertEquals(cells(files, 7)["A2"], cells(files, 5)["W3"])
        assertNull(cells(files, 7)["K2"])
        assertNull(cells(files, 7)["N2"])
        assertNull(cells(files, 8)["B2"])
        assertContains(files.getValue("xl/workbook.xml"), """activeTab="5"""")
        assertEquals(setOf("[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/styles.xml") +
            (1..10).map { "xl/worksheets/sheet$it.xml" }, files.keys)
    }

    @Test fun investmentActivitySeparatesCurrenciesCashDatesAndUnknownSettlements() {
        val tw = InvestmentEvent("b1", "2026-01-08", InvestmentKind.BUY, "0050", "台灣50", 3, 3112,
            feeMinor = 100, bankAccountId = bank.id, settlementDate = "2026-01-12", wholeDollarGross = true)
        val us = InvestmentEvent("b2", "2026-01-08", InvestmentKind.BUY, "NVDA", "輝達", 2, 10000,
            bankAccountId = bank.id, us = UsTradeDetails())
        val paid = InvestmentEvent("d", "2026-01-09", InvestmentKind.DIVIDEND, "NVDA", amountMinor = 2100,
            bankAccountId = bank.id, us = UsTradeDetails(grossDividendUsdMinor = 100, withholdingUsdMinor = 30))
        val sell = us.copy(id = "s", date = "2026-01-10", kind = InvestmentKind.SELL, shares = 1,
            settlementDate = "2026-01-13", us = UsTradeDetails(settledTwdMinor = 320000))
        val events = listOf(paid, tw, us, sell, tw.copy(id = "future", date = "2026-01-15", settlementDate = null),
            InvestmentEvent("deposit", "2026-01-07", InvestmentKind.DEPOSIT, amountMinor = 5000, bankAccountId = bank.id),
            InvestmentEvent("q", "2026-01-09", InvestmentKind.QUOTE, "0050", priceMinor = 3500))
        val files = unzip(AnalysisWorkbook.encode(LedgerSnapshot(accounts = listOf(bank), investments = events),
            LocalDate.parse("2026-01-10")))
        val rows = cells(files, 5)
        val activity = files.getValue("xl/worksheets/sheet5.xml")
        assertContains(activity, """<c r="H3" s="2"><v>31.12</v></c>""") // TWD price per share
        assertContains(activity, """<c r="I3" s="6"><v>93.00</v></c>""") // TWD gross
        assertContains(activity, """<c r="I4" s="2"><v>200.00</v></c>""") // USD gross
        assertContains(activity, """<c r="R5" s="2"><v>0.30</v></c>""") // USD tax
        assertEquals(listOf("入金（銀行轉券商）", "買進", "買進", "配息", "賣出"), (2..6).map { rows["B$it"] })
        assertNull(rows["A7"])
        assertEquals("-50.00", rows["O2"])
        assertEquals(listOf("0050", "TWD", "31.12", "93.00", "1.00", "0.00", "待交割", "-94.00"),
            listOf("D3","G3","H3","I3","J3","K3","N3","O3").map(rows::get))
        assertEquals("USD", rows["G4"])
        assertEquals("200.00", rows["I4"])
        assertEquals("待確認台幣", rows["N4"])
        assertTrue(listOf("J4", "K4", "M4", "O4").all { rows[it] == null })
        assertEquals(listOf("已入帳", "21.00", "21.00", "1.00", "0.30"),
            listOf("N5","O5","P5","Q5","R5").map(rows::get))
        assertEquals("待交割", rows["N6"])
        assertEquals("預扣稅 USD", rows["R1"])
        assertEquals("3200.00", rows["O6"])
        assertEquals("32.000000", rows["U6"])
        assertNull(rows["U5"])
        assertEquals("待指定", rows["V4"])
        assertEquals("指定日期", rows["V6"])
    }

    /** Reused for independent reader checks. No real account data or external files are needed. */
    fun sampleWorkbook(): ByteArray {
        val rule = RecurringRule("rule-private-id", "月租", TransactionType.EXPENSE, 5000, bank.id,
            "housing", "2026-02-03", RecurrenceFrequency.MONTHLY)
        val bill = CardBill(credit.id, "2026-01", bank.id, "2025-12-20", "2026-01-20", "2026-02-02", 3000)
        val planning = PlanningData(rules = listOf(rule), budgets = listOf(MonthlyBudget("budget", "2026-02", "住所", 10000)),
            cardBills = listOf(bill))
        val expense = Transaction("paid", "2026-02-01", TransactionType.EXPENSE, "水費", 2000,
            fromAccountId = bank.id, categoryId = "housing")
        val salary = Transaction("salary", "2026-02-02", TransactionType.INCOME, "預計薪資", 40000, toAccountId = bank.id)
        val fill = InvestmentEvent("buy-private-id", "2026-02-01", InvestmentKind.BUY, "0050", "台灣50", 8, 10000,
            feeMinor = 100, bankAccountId = bank.id, settlementDate = "2026-02-02")
        val book = LedgerSnapshot(accounts = listOf(bank, credit), planning = planning,
            categories = listOf(Category("housing", "住所", "住房")),
            transactions = listOf(expense, expense.copy(id = "future", date = "2026-02-05"), salary),
            investments = listOf(fill, fill.copy(id = "second", shares = 2, settlementDate = "2026-02-03")))
        return AnalysisWorkbook.encode(book, asOf, thresholdMinor = 15000)
    }

    @Test fun forecastSeparatesSettlementsPlansAndActualsWithoutDuplicatingHoldings() {
        val files = unzip(sampleWorkbook())
        assertFalse(files.values.any { "private-id" in it })
        val overview = cells(files, 6)
        assertEquals("978.00", overview["B2"]) // 980 in bank + 1000 in shares - 1002 awaiting settlement
        assertEquals("980.00", overview["B3"])
        assertEquals("1000.00", overview["B5"])
        assertEquals("-1002.00", overview["B7"])
        assertEquals("0.00", overview["B8"])
        assertEquals("20.00", overview["B9"])
        assertEquals("150.00", overview["B11"])
        val days = cells(files, 7)
        assertEquals("1", days["D3"])
        assertEquals("-801.00", days["F3"])
        assertEquals("-30.00", days["G3"])
        assertEquals("549.00", days["K3"]) // includes forecast salary of 400
        assertEquals("149.00", days["L3"]) // excludes salary
        assertEquals("餘額偏低", days["O3"])
        assertEquals("-50.00", days["H4"])
        assertEquals("-102.00", days["L4"])
        assertEquals("102.00", days["N4"])
        assertEquals("交割不足", days["O4"])
        val accounts = cells(files, 3)
        val bankRow = if (accounts["B2"] == bank.name) 2 else 3
        assertEquals(accounts["G$bankRow"], days["C3"])
        assertEquals(accounts["G$bankRow"], cells(files, 5)["T2"])
        assertEquals(days["A3"], cells(files, 5)["W2"])
        assertEquals(accounts["G$bankRow"], cells(files, 2)["V2"])
        assertEquals("-1002.00", accounts["H$bankRow"])
        assertEquals("278.00", accounts["K$bankRow"])
        val plans = cells(files, 9)
        assertEquals("每月", plans["F2"])
        assertEquals("50.00", plans["I2"])
        assertEquals("20.00", plans["L3"]) // the future expense is not posted yet
        assertEquals("0.20000000", plans["M3"])
        assertEquals("80.00", plans["N3"])
        assertEquals("50.00", plans["O3"])
        assertEquals("40.00", plans["R3"])
        assertEquals("60.00", plans["S3"])
        assertEquals("0.00", plans["T3"])
        assertEquals(asOf.toString(), cells(files, 10)["B2"])
        assertContentEquals(sampleWorkbook(), sampleWorkbook())
    }

    @Test fun monthlyChangesSeparateSavingsFromDividendsAndSkipMissingMonths() {
        val salary = Transaction("salary", "2025-12-25", TransactionType.INCOME, "收入", 1000, toAccountId = bank.id)
        val dividend = InvestmentEvent("dividend", "2026-01-15", InvestmentKind.DIVIDEND, "0050", amountMinor = 100,
            bankAccountId = bank.id)
        val book = LedgerSnapshot(accounts = listOf(bank), transactions = listOf(salary,
            salary.copy(id = "next", date = "2026-01-25")), investments = listOf(dividend))
        val history = cells(unzip(AnalysisWorkbook.encode(book, asOf)), 8)
        assertEquals("1010.00", history["B2"])
        assertNull(history["H2"])
        assertEquals("1021.00", history["B3"])
        assertEquals("11.00", history["H3"])
        assertEquals("10.00", history["I3"])
        assertEquals("1.00", history["J3"])
    }

    @Test fun emptyLedgerAndBrokerCashRemainReadableWithoutFakeProjectionOrCost() {
        val empty = unzip(AnalysisWorkbook.encode(LedgerSnapshot(), asOf))
        assertEquals("0.00", cells(empty, 6)["B2"])
        assertNull(cells(empty, 7)["A2"])
        assertNull(cells(empty, 8)["A2"])
        val deposit = InvestmentEvent("deposit", "2026-01-21", InvestmentKind.DEPOSIT,
            amountMinor = 25000, bankAccountId = bank.id)
        val broker = unzip(AnalysisWorkbook.encode(LedgerSnapshot(accounts = listOf(bank), investments = listOf(deposit)), asOf))
        assertEquals("BROKER", cells(broker, 3)["G3"])
        assertEquals("1000.00", cells(broker, 6)["B2"])
        assertEquals("750.00", cells(broker, 6)["B3"])
        assertEquals("250.00", cells(broker, 6)["B4"])
    }

    private fun unzip(bytes: ByteArray): Map<String, String> = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        buildMap {
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes().decodeToString())
            }
        }
    }

    private fun cells(files: Map<String, String>, sheet: Int): Map<String, String> {
        val xml = files.getValue("xl/worksheets/sheet$sheet.xml")
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val list = document.getElementsByTagName("c")
        return (0 until list.length).associate {
            val cell = list.item(it) as Element
            cell.getAttribute("r") to cell.textContent
        }
    }
}
