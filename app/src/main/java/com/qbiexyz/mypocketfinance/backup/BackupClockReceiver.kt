package com.qbiexyz.mypocketfinance.backup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Recompute local clock slots after reboot, package replacement, clock or timezone changes. */
class BackupClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { BackupManager(context).rearmAfterSystemChange() }
            catch (_: Exception) { android.util.Log.w("BackupClock", "Clock reschedule failed; opening the app will retry") }
            finally { pending.finish() }
        }
    }
}
