package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class CashForecastTest {
    private val date = LocalDate.parse("2026-12-14")
    private val bank = Account("a", "甲", AccountKind.BANK, 1_000_000)
    private val other = Account("b", "乙", AccountKind.BANK, 500_000)
    private val card = Account("card", "信用卡", AccountKind.CREDIT, 200_000)
    private val book = LedgerSnapshot(accounts = listOf(bank, other, card), categories = listOf(Category("rent", "住", "租金")))
    private val buy = InvestmentEvent("buy", date.toString(), InvestmentKind.BUY, "0050", shares = 100,
        priceMinor = 12_000, bankAccountId = bank.id, settlementDate = "2026-12-15")
    private val salary = Transaction("salary", "2026-12-16", TransactionType.INCOME, "薪資", 3_000_000, toAccountId = bank.id)
    private val bill = CardBill(card.id, "2026-12", bank.id, "2026-11-10", "2026-12-10", "2026-12-16", 200_000)
    private val rent = RecurringRule("rent", "房租", TransactionType.EXPENSE, 100_000,
        bank.id, "rent", "2026-12-15", RecurrenceFrequency.MONTHLY)
    private fun forecast(s: LedgerSnapshot) = CashForecast.days(s, date).filter { it.accountId == bank.id }

    @Test fun earliestMinimumCoversLaterBillsAndExcludesUnpostedSalary() {
        val ledger = book.copy(accounts = listOf(bank.copy(openingMinor = 3_000_000), other, card),
            investments = listOf(buy.copy(priceMinor = 5_000)), transactions = listOf(salary),
            planning = PlanningData(cardBills = listOf(bill.copy(actualMinor = 1_500_000))))
        val days = forecast(ledger)
        assertNull(CashForecast.warning(days))
        val low = CashForecast.minimum(days.reversed())
        assertEquals(date.plusDays(2), low.date)
        assertEquals(1_000_000.toBigInteger(), low.conservativeMinor)
        assertEquals(4_000_000.toBigInteger(), low.knownBalanceMinor)
    }

    @Test fun firstShortfallUsesTheEarliestDateEvenWhenTheLargestGapIsLater() {
        val ledger = book.copy(investments = listOf(buy), transactions = listOf(salary),
            planning = PlanningData(cardBills = listOf(bill)))
        val days = forecast(ledger).reversed()
        val first = assertNotNull(CashForecast.firstShortfall(days))
        val worst = assertNotNull(CashForecast.warning(days))
        assertEquals(date.plusDays(1), first.date)
        assertEquals(200_000.toBigInteger(), first.knownGapMinor)
        assertEquals(date.plusDays(2), worst.date)
        assertEquals(400_000.toBigInteger(), worst.knownGapMinor)
        assertEquals("card:2026-12", worst.items.single { it.kind == ForecastKind.BILL }.sourceId)
        assertNull(CashForecast.firstShortfall(forecast(book)))
    }

    @Test fun oldestOverdueTargetAdvancesAfterSkippingAndExcludesManuallyPaidRules() {
        val latest = rent.copy(startDate = "2026-12-13")
        val first = rent.copy(id = "first", startDate = "2026-12-01")
        val paid = rent.copy(id = "paid", startDate = "2026-11-29")
        val manual = Transaction("manual", paid.startDate, paid.type, paid.title, paid.amountMinor,
            bank.id, categoryId = paid.categoryId)
        val ledger = book.copy(transactions = listOf(manual), planning = PlanningData(rules = listOf(latest, first, paid)))
        val overdue = forecast(ledger).first().overdue
        assertEquals(2, overdue.count)
        assertEquals(DueOccurrence(first, first.startDate), overdue.oldest)
        val after = forecast(Planning.skip(ledger, first.id, first.startDate, date)).first().overdue
        assertEquals(DueOccurrence(latest, latest.startDate), after.oldest)
        assertEquals(latest.amountMinor.toBigInteger(), after.amountMinor)
    }

    @Test fun safetyAppliesToDebitsOnDefaultAndSettlementAccountsButNegativeAlwaysAlerts() {
        val debit = Transaction("debit", "2026-12-15", TransactionType.EXPENSE, "繳費", 10_000, other.id, categoryId = "rent")
        val ledger = book.copy(transactions = listOf(debit))
        val ordinary = CashForecast.days(ledger, date)
        assertNull(CashForecast.warning(ordinary))
        assertNull(ordinary.first { it.accountId == other.id }.safetyGapMinor)
        val scoped = CashForecast.days(ledger, date, defaultSettlementId = other.id)
        val alert = assertNotNull(CashForecast.warning(scoped))
        assertEquals(date.plusDays(1), alert.date)
        assertEquals(10_000.toBigInteger(), alert.safetyGapMinor)
        assertEquals(0.toBigInteger(), alert.knownGapMinor)
        val sameDay = ledger.copy(transactions = listOf(debit.copy(date = date.toString())))
        val posted = assertNotNull(CashForecast.warning(CashForecast.days(sameDay, date, defaultSettlementId = other.id)))
        assertEquals(490_000.toBigInteger(), posted.balanceMinor)
        assertEquals(0.toBigInteger(), posted.netMinor)
        assertTrue(posted.debitAlreadyPosted)
        assertNull(CashForecast.warning(CashForecast.days(ledger, date, thresholdMinor = 0, defaultSettlementId = other.id)))
        val live = buy.copy(bankAccountId = other.id, shares = 1, settlementDate = "2026-12-17")
        val scheduled = CashForecast.days(ledger.copy(investments = listOf(live)), date)
        assertTrue(scheduled.single { it.accountId == other.id && it.date == date.plusDays(1) }.warnLow)
        val lowest = assertNotNull(CashForecast.warning(scheduled))
        assertEquals(date.plusDays(3), lowest.date)
        assertEquals(22_000.toBigInteger(), lowest.safetyGapMinor)
        val negative = ledger.copy(transactions = listOf(debit.copy(amountMinor = other.openingMinor + 900L)))
        val deficit = assertNotNull(CashForecast.warning(CashForecast.days(negative, date)))
        assertEquals(900.toBigInteger(), deficit.knownGapMinor)
        assertNull(deficit.safetyGapMinor)
        val idle = book.copy(accounts = listOf(bank.copy(openingMinor = -1L)))
        assertEquals(date, CashForecast.warning(CashForecast.days(idle, date))?.date)
    }

    @Test fun overdueExpensesAreAnAlternateScenarioNotAnotherPostedCharge() {
        val overdue = rent.copy(startDate = "2026-12-13", amountMinor = 800_000L)
        val ledger = book.copy(investments = listOf(buy.copy(shares = 30)), planning = PlanningData(rules = listOf(overdue)))
        val lower = forecast(ledger)[1]
        assertEquals(640_000.toBigInteger(), lower.balanceMinor)
        assertEquals(1, lower.overdue.count)
        assertEquals(160_000.toBigInteger(), lower.overdueGapMinor)
        assertEquals(lower, CashForecast.warning(forecast(ledger)))
        val manual = Transaction("paid", overdue.startDate, overdue.type, overdue.title, overdue.amountMinor,
            bank.id, categoryId = overdue.categoryId)
        assertEquals(0, forecast(ledger.copy(transactions = listOf(manual)))[1].overdue.count)
        assertNull(CashForecast.warning(forecast(Planning.skip(ledger, overdue.id, overdue.startDate, date))))
    }

    @Test fun sameCandidateAppliesToOneStatementAndUnconfirmedPaymentCanExposeDeficit() {
        val paid = Transaction("paid", "2026-12-12", TransactionType.REPAYMENT, "手繳", 50_000, bank.id, card.id)
        val prior = bill.copy(month = "2026-11", startDate = "2026-10-10", closeDate = "2026-11-10", dueDate = "2026-12-13")
        val ledger = book.copy(accounts = listOf(bank.copy(openingMinor = 225_000L), card), transactions = listOf(paid),
            planning = PlanningData(cardBills = listOf(bill, prior)))
        val projections = CardStatements.projections(ledger, date)
        assertEquals(listOf(prior, bill), projections.map { it.bill })
        assertEquals(listOf(paid), projections.first().matched)
        assertTrue(projections.last().matched.isEmpty())
        val due = forecast(ledger).first()
        assertEquals(25_000.toBigInteger(), due.balanceMinor)
        assertEquals(25_000.toBigInteger(), due.possibleGapMinor)
        assertEquals(50_000.toBigInteger(), due.unverifiedCardMinor)
        val review = CardPaymentReview(CardStatements.manualPayments(ledger, prior, date), projections.first().matched.map { it.id })
        val confirmed = CardStatements.confirm(ledger, prior, review, date)
        assertEquals(150_000L, confirmed.transactions.last().amountMinor)
        assertEquals(0.toBigInteger(), forecast(confirmed).first().possibleGapMinor)
        assertEquals(due.balanceMinor, forecast(confirmed).first().balanceMinor)
    }

    @Test fun scheduledIncomeDoesNotHideAShortfallAndSameDaySettlementsNetByBank() {
        val sale = buy.copy(id = "sale", kind = InvestmentKind.SELL, shares = 10, priceMinor = 10_000)
        val later = sale.copy(id = "later", settlementDate = "2026-12-17", shares = 30)
        val ledger = book.copy(investments = listOf(buy, sale, later), transactions = listOf(salary))
        val rows = forecast(ledger)
        assertEquals(8, rows.size)
        assertEquals(date.plusDays(7), rows.last().date)
        assertEquals(bank.openingMinor.toBigInteger(), rows.first().balanceMinor)
        assertEquals((-100_000).toBigInteger(), rows[1].balanceMinor)
        assertEquals(2, rows[1].items.count { it.isSettlement })
        assertTrue(rows[1].belowThreshold)
        assertEquals(2_900_000.toBigInteger(), rows[2].balanceMinor)
        assertEquals((-100_000).toBigInteger(), rows[2].conservativeMinor)
        assertEquals(200_000.toBigInteger(), rows[3].conservativeMinor)
        assertTrue(rows[3].belowThreshold)
        val second = CashForecast.days(ledger, date).filter { it.accountId == other.id }
        assertTrue(second.all { !it.belowThreshold && it.balanceMinor == other.openingMinor.toBigInteger() })
        val earlierSalary = ledger.copy(transactions = listOf(salary.copy(date = buy.settlementDate!!)))
        assertEquals((-100_000).toBigInteger(), forecast(earlierSalary)[1].conservativeMinor)
        assertEquals(2_900_000.toBigInteger(), forecast(earlierSalary)[1].balanceMinor)
        assertEquals(ledger.transactions, listOf(salary))
    }

    @Test fun unknownTwdIsCarriedForwardAndDoesNotEraseKnownDebitsOrMixBanks() {
        val missing = buy.copy(id = "missing", symbol = "AAPL", us = UsTradeDetails(), settlementDate = "2026-12-16")
        val rows = forecast(book.copy(investments = listOf(buy, missing)))
        assertFalse(rows[1].unknown)
        assertEquals((-200_000).toBigInteger(), rows[1].balanceMinor)
        assertTrue(rows.drop(2).all { it.unknown && it.balanceMinor == null && it.belowThreshold })
        assertNull(rows[2].items.single().amountMinor)
        assertEquals(missing.settlementDate, rows[2].items.single().settlementGroup)
        val past = missing.copy(date = "2026-12-10", settlementDate = null)
        val backdated = past.copy(id = "other", settlementDate = "2026-12-12")
        val delayed = forecast(book.copy(investments = listOf(past, backdated))).first()
        assertEquals(setOf("", "2026-12-12"), delayed.items.map { it.settlementGroup }.toSet())
        val all = CashForecast.days(book.copy(investments = listOf(past)), date)
        assertTrue(all.filter { it.accountId == bank.id }.all { it.unknown })
        assertTrue(all.filter { it.accountId == other.id }.none { it.unknown })
        val confirmed = missing.copy(us = UsTradeDetails(settledTwdMinor = 300_000))
        val settledBook = book.copy(investments = listOf(confirmed))
        assertEquals(700_000.toBigInteger(), forecast(settledBook)[2].balanceMinor)
        val settled = CashForecast.days(settledBook, date.plusDays(2), days = 0).first { it.accountId == bank.id }
        assertEquals(700_000.toBigInteger(), settled.balanceMinor)
        assertTrue(settled.items.isEmpty())
    }

    @Test fun billsDeductOnlyWhatRemainsAfterPostedAndScheduledPayments() {
        val paid = Transaction("paid", date.toString(), TransactionType.REPAYMENT, "繳款", 50_000, bank.id, card.id)
        val scheduled = paid.copy(id = "scheduled", date = bill.dueDate, amountMinor = 70_000)
        val ledger = book.copy(transactions = listOf(paid, scheduled), planning = PlanningData(cardBills = listOf(bill)))
        val rows = forecast(ledger)
        assertEquals(950_000.toBigInteger(), rows.first().balanceMinor)
        assertEquals(-80_000L, rows[2].items.single { it.kind == ForecastKind.BILL }.amountMinor)
        assertEquals(800_000.toBigInteger(), rows[2].balanceMinor)
        val done = ledger.copy(transactions = listOf(paid.copy(amountMinor = bill.actualMinor)),
            planning = PlanningData(cardBills = listOf(bill.copy(confirmed = true, repaymentIds = listOf(paid.id)))))
        assertTrue(forecast(done).all { it.items.isEmpty() && it.balanceMinor == 800_000.toBigInteger() })
    }

    @Test fun matchedManualEntryOffsetsOnlyOneRuleAndTransferChangesBothBanks() {
        val manual = Transaction("manual", rent.startDate, rent.type, rent.title, rent.amountMinor, bank.id, categoryId = rent.categoryId)
        val transfer = Transaction("transfer", "2026-12-16", TransactionType.TRANSFER, "轉帳", 300_000, bank.id, other.id)
        val ledger = book.copy(transactions = listOf(manual, transfer),
            planning = PlanningData(rules = listOf(rent, rent.copy(id = "second"))))
        val rows = forecast(ledger)
        assertEquals(1, rows[1].items.count { it.kind == ForecastKind.RECURRING })
        assertEquals(800_000.toBigInteger(), rows[1].balanceMinor)
        assertEquals(500_000.toBigInteger(), rows[2].balanceMinor)
        assertFalse(rows[2].belowThreshold)
        val last = CashForecast.days(ledger, date, days = 2, thresholdMinor = 500_001L)
        assertTrue(last.last { it.accountId == bank.id }.belowThreshold)
        assertEquals(800_000.toBigInteger(), last.last { it.accountId == other.id }.balanceMinor)
    }
}
