package com.qbiexyz.mypocketfinance.planning

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.qbiexyz.mypocketfinance.MainActivity
import com.qbiexyz.mypocketfinance.R
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.Planning
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Local reminders only: checking this schedule never confirms an occurrence or writes a transaction. */
class PlanningReminders(context: Context) {
    private val context = context.applicationContext
    private val delivery = AndroidReminderDelivery(this.context)
    private val status = this.context.getSharedPreferences("planning_reminders", Context.MODE_PRIVATE)

    fun schedule() {
        delivery.createChannel()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, periodicRequest()
        )
    }

    /** Preserve a catch-up requested while a previous check is already reading the ledger. */
    fun enqueueCheck() {
        WorkManager.getInstance(context).enqueueUniqueWork(
            CHECK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, checkRequest()
        )
    }

    fun enabled(): Boolean = delivery.enabled()

    suspend fun checkNow() = withContext(Dispatchers.IO) {
        PlanningReminderCheck(
            readSnapshot = { LedgerRepository.get(context).snapshot() },
            delivery = delivery,
            lastNotifiedDay = { status.getString(LAST_DAY, null) },
            markNotified = { day ->
                check(status.edit().putString(LAST_DAY, day).commit()) { "無法保存提醒狀態" }
            }
        ).check()
    }

    companion object {
        const val EXTRA_OPEN_PLANNING = "open_planning"
        internal const val PERIODIC_NAME = "planning-reminders-periodic"
        internal const val CHECK_NAME = "planning-reminders-check"
        private const val LAST_DAY = "last_notified_taipei_day"

        // No network constraint, exact alarm, foreground service, or financial data in WorkData.
        internal fun periodicRequest(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<PlanningReminderWorker>(12, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()

        internal fun checkRequest(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<PlanningReminderWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
    }
}

class PlanningReminderWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        PlanningReminders(applicationContext).checkNow()
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A later periodic/foreground check is still available after bounded transient retries.
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}

internal interface ReminderDelivery {
    fun enabled(): Boolean
    /** False means permission/channel was disabled before delivery; never record that as notified. */
    fun show(): Boolean
    fun clear()
}

/** The only state written here is local notification metadata, never the ledger snapshot. */
internal class PlanningReminderCheck(
    private val readSnapshot: suspend () -> LedgerSnapshot,
    private val delivery: ReminderDelivery,
    private val lastNotifiedDay: () -> String?,
    private val markNotified: (String) -> Unit,
    private val today: () -> LocalDate = { LocalDate.now(ZoneId.of("Asia/Taipei")) }
) {
    suspend fun check() = checkLock.withLock {
        val date = today()
        val pending = Planning.pending(readSnapshot(), through = date, limit = 1).isNotEmpty()
        if (!pending) {
            delivery.clear()
        } else if (delivery.enabled() && lastNotifiedDay() != date.toString() && delivery.show()) {
            markNotified(date.toString())
        }
    }

    companion object {
        // Periodic and catch-up workers may overlap; serialize the read/deliver/dedupe operation.
        private val checkLock = Mutex()
    }
}

internal class AndroidReminderDelivery(private val context: Context) : ReminderDelivery {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannel() {
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "固定收支提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "提醒手動確認到期的固定收支，不會自動記帳"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }

    override fun enabled(): Boolean {
        createChannel()
        return (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    @SuppressLint("MissingPermission") // Checked immediately before notify; revocation is handled below.
    override fun show(): Boolean {
        if (!enabled()) return false
        return try {
            manager.notify(NOTIFICATION_ID, notification())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    override fun clear() { manager.cancel(NOTIFICATION_ID) }

    internal fun notification(): Notification {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(PlanningReminders.EXTRA_OPEN_PLANNING, true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher).setContentTitle("口袋帳本")
            .setContentText("有待處理的提醒，開啟 App 查看").build()
        // Deliberately omit amounts, rule/account titles, dates and even the pending count.
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("固定收支待確認")
            .setContentText("開啟口袋帳本查看待處理項目")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
    }

    companion object {
        internal const val CHANNEL_ID = "planning-reminders"
        internal const val NOTIFICATION_ID = 2001
    }
}
