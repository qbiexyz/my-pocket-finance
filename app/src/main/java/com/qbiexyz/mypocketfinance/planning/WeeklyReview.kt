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
import androidx.core.content.edit
import androidx.work.*
import com.qbiexyz.mypocketfinance.MainActivity
import com.qbiexyz.mypocketfinance.R
import java.time.*
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit

/** The key is Monday, including when Android delivers a Sunday reminder on Monday. */
internal object ReviewClock {
    val zone: ZoneId = ZoneId.of("Asia/Taipei")
    fun sunday(now: ZonedDateTime): LocalDate = now.withZoneSameInstant(zone).toLocalDate()
        .with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))

    fun due(now: ZonedDateTime): LocalDate? {
        val local = now.withZoneSameInstant(zone)
        val day = sunday(local)
        val hour = local.hour
        val deliver = (local.toLocalDate() == day && hour == 22) ||
            (local.toLocalDate() == day.plusDays(1) && hour in 8..21)
        return if (deliver) day.minusDays(6) else null
    }

    fun next(now: ZonedDateTime): ZonedDateTime {
        val day = sunday(now)
        val target = day.atTime(22, 0).atZone(zone)
        val catchUp = day.plusDays(1).atTime(8, 0).atZone(zone)
        return when {
            now < target -> target
            now < catchUp -> catchUp
            else -> target.plusWeeks(1)
        }
    }
}

/** No ledger access, no network. Each wake-up checks the wall clock again. */
internal class WeeklyReview(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("weekly-review", Context.MODE_PRIVATE)
    private val manager = app.getSystemService(NotificationManager::class.java)
    val requested get() = prefs.getBoolean("enabled", true)

    fun configure(enabled: Boolean) {
        synchronized(lock) {
            prefs.edit { putBoolean("enabled", enabled) }
            if (!enabled) {
                manager.cancel(ID)
                WorkManager.getInstance(app).cancelAllWorkByTag(TAG)
            } else schedule()
        }
    }

    fun available(): Boolean {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "每週財務回顧", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "每週日晚上 10 點提醒查看當週收支，不含帳戶或金額"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
        return (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(app).areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    @SuppressLint("MissingPermission")
    fun schedule(now: ZonedDateTime = ZonedDateTime.now(ReviewClock.zone)) = synchronized(lock) {
        if (!requested || !available()) return@synchronized
        val week = ReviewClock.due(now)
        val already = prefs.getString("sent", null)
        var next = ReviewClock.next(now)
        if (week != null && already != week.toString()) {
            try {
                manager.notify(ID, notification(week))
                prefs.edit { putString("sent", week.toString()) }
            } catch (_: SecurityException) {
                // System permission can change between the check and delivery.
                return@synchronized
            }
        }
        if (next.dayOfWeek == DayOfWeek.MONDAY && prefs.getString("sent", null) == ReviewClock.sunday(now).minusDays(6).toString()) {
            next = next.toLocalDate().plusDays(6).atTime(22, 0).atZone(ReviewClock.zone)
        }
        val request = OneTimeWorkRequestBuilder<WeeklyReviewWorker>()
            // Round up to avoid an early wake-up caused by truncating fractional milliseconds.
            .setInitialDelay(Duration.between(now, next).toMillis() + 1L, TimeUnit.MILLISECONDS)
            .addTag(TAG).build()
        WorkManager.getInstance(app).enqueueUniqueWork("$TAG-${next.toEpochSecond()}", ExistingWorkPolicy.KEEP, request)
        Unit
    }

    internal fun notification(week: LocalDate): Notification {
        val intent = Intent(app, MainActivity::class.java)
            .putExtra(EXTRA, week.toString())
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(app, ID, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val public = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("口袋帳本").setContentText("開啟 App 查看回顧").build()
        return NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("每週財務回顧").setContentText("週報已準備好，點選回顧收支變化與近期待辦。")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(open)
            .setTimeoutAfter(TimeUnit.DAYS.toMillis(2)).setAutoCancel(true).build()
    }

    companion object {
        const val EXTRA = "open_weekly_review"
        const val CHANNEL = "weekly-review"
        private const val TAG = "weekly-review-clock"
        private const val ID = 2002
        private val lock = Any()
    }
}

class WeeklyReviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        WeeklyReview(applicationContext).schedule()
        return Result.success()
    }
}
