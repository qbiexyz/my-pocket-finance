package com.qbiexyz.mypocketfinance.planning

import android.app.Notification
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses a fake notification sink and synthetic snapshots; never schedules work or opens a ledger. */
@RunWith(AndroidJUnit4::class)
class PlanningRemindersTest {
    private lateinit var context: Context
    private var day = LocalDate.of(2026, 10, 14)
    private var lastDay: String? = null
    private var snapshot = fixture()
    private lateinit var delivery: FakeDelivery

    @Before fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse("Tests must run without GitHub credentials", BackupManager(context).connected())
        delivery = FakeDelivery()
    }

    @Test fun concurrentPeriodicAndCatchUpChecksDeliverOnlyOncePerDayWithoutCreatingTransactions() = runBlocking {
        val original = snapshot
        val check = checker(read = { delay(5); snapshot })

        coroutineScope { (1..20).map { async(Dispatchers.Default) { check.check() } }.awaitAll() }

        assertEquals(1, delivery.shown)
        assertEquals("2026-10-14", lastDay)
        assertEquals(original, snapshot)
        assertEquals(emptyList<RecurringOccurrence>(), snapshot.planning.occurrences)
        assertEquals(emptyList<Transaction>(), snapshot.transactions)
        day = day.plusDays(1)
        check.check()
        assertEquals(2, delivery.shown)
        assertEquals("2026-10-15", lastDay)
        assertEquals(original, snapshot)
    }

    @Test fun deniedPermissionDoesNotConsumeDayAndGrantAllowsImmediateCatchUp() = runBlocking {
        delivery.allowed = false
        val check = checker()
        check.check()

        assertEquals(0, delivery.shown)
        assertNull(lastDay)
        assertEquals(1, Planning.pending(snapshot, day).size)

        delivery.allowed = true
        check.check()
        check.check()

        assertEquals(1, delivery.shown)
        assertEquals(day.toString(), lastDay)
    }

    @Test fun permissionRevokedDuringDeliveryDoesNotMarkNotified() = runBlocking {
        delivery.acceptDelivery = false
        checker().check()
        assertNull(lastDay)
        assertEquals(0, delivery.shown)

        delivery.acceptDelivery = true
        checker().check()
        assertEquals(1, delivery.shown)
        assertEquals(day.toString(), lastDay)
    }

    @Test fun completedSkippedPausedAndFutureItemsClearNotificationWithoutFinancialMutation() = runBlocking {
        val pending = fixture()
        val confirmed = Planning.confirm(pending, "rule", "2026-10-14", 12_345, "2026-10-14", day)
        val variants = listOf(
            LedgerSnapshot(),
            Planning.skip(pending, "rule", "2026-10-14", day),
            confirmed,
            pending.copy(planning = pending.planning.copy(rules = pending.planning.rules.map { it.copy(active = false) })),
            pending.copy(planning = pending.planning.copy(rules = pending.planning.rules.map { it.copy(startDate = "2026-10-15") }))
        )
        variants.forEach { candidate ->
            snapshot = candidate
            checker().check()
            assertEquals(candidate, snapshot)
        }
        assertEquals(variants.size, delivery.cleared)
        assertEquals(0, delivery.shown)
        assertNull(lastDay)
    }

    @Test fun clearingAllPendingDoesNotResetDailyLimitForNewPendingOnSameDay() = runBlocking {
        checker().check()
        snapshot = Planning.skip(snapshot, "rule", "2026-10-14", day)
        checker().check()
        snapshot = Planning.saveRule(snapshot, snapshot.planning.rules.single().copy(id = "new-rule"))
        checker().check()

        assertEquals(1, delivery.shown)
        assertEquals(1, delivery.cleared)
        assertEquals(day.toString(), lastDay)
    }

    @Test fun transientReadAndDeliveryFailuresRemainRetryableWithoutLosingDailyNotification() = runBlocking {
        val readFailure = runCatching { checker(read = { throw IOException("synthetic read failure") }).check() }
        assertTrue(readFailure.isFailure)
        assertEquals(0, delivery.shown)
        assertNull(lastDay)

        delivery.failDelivery = true
        assertTrue(runCatching { checker().check() }.isFailure)
        assertNull(lastDay)

        delivery.failDelivery = false
        checker().check()
        assertEquals(1, delivery.shown)
        assertEquals(day.toString(), lastDay)
        assertEquals(emptyList<Transaction>(), snapshot.transactions)
    }

    @Test fun oldOverdueItemsStillNotifyWhileFutureItemsDoNot() = runBlocking {
        snapshot = fixture().let { it.copy(planning = it.planning.copy(rules = it.planning.rules.map { rule -> rule.copy(startDate = "2000-01-31") })) }
        val original = snapshot
        checker().check()

        assertEquals(1, delivery.shown)
        assertEquals(original, snapshot)
        assertTrue(Planning.pending(snapshot, day, limit = 1).single().dueDate < "2026-01-01")
    }

    @Test fun notificationTextAndPublicVersionNeverExposeFinancialDetails() {
        val notification = AndroidReminderDelivery(context).notification()
        try {
            assertEquals("固定收支待確認", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("開啟口袋帳本查看待處理項目", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
            assertNotNull(notification.contentIntent)
            assertNotNull(notification.publicVersion)
            assertEquals("口袋帳本", notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("有待處理的提醒，開啟 App 查看", notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertFalse(notification.extras.toString().contains("敏感合成帳戶"))
            assertFalse(notification.extras.toString().contains("12345"))
        } finally { notification.contentIntent.cancel() }
    }

    private fun checker(read: suspend () -> LedgerSnapshot = { snapshot }) = PlanningReminderCheck(
        readSnapshot = read, delivery = delivery, lastNotifiedDay = { lastDay },
        markNotified = { lastDay = it }, today = { day }
    )

    private class FakeDelivery : ReminderDelivery {
        var allowed = true
        var acceptDelivery = true
        var failDelivery = false
        var shown = 0
        var cleared = 0
        override fun enabled() = allowed
        override fun show(): Boolean {
            if (failDelivery) throw IOException("synthetic notification failure")
            if (!acceptDelivery) return false
            shown++
            return true
        }
        override fun clear() { cleared++ }
    }

    companion object {
        private fun fixture() = LedgerSnapshot(
            accounts = listOf(Account("bank", "敏感合成帳戶", AccountKind.BANK, 100_000)),
            categories = listOf(Category("home", "居住", "租金")),
            planning = PlanningData(rules = listOf(RecurringRule(
                "rule", "敏感合成收支", TransactionType.EXPENSE, 12_345, "bank", "home", "2026-10-14", RecurrenceFrequency.MONTHLY
            )))
        )
    }
}
