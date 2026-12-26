package com.qbiexyz.mypocketfinance

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.qbiexyz.mypocketfinance.planning.PlanningReminders
import com.qbiexyz.mypocketfinance.planning.WeeklyReview
import androidx.compose.runtime.mutableStateOf
import com.qbiexyz.mypocketfinance.ui.PocketFinanceApp

class MainActivity : ComponentActivity() {
    private val viewModel: FinanceViewModel by viewModels()
    private var planningRequest by mutableIntStateOf(0)
    private var quickEntryRequest by mutableIntStateOf(0)
    private var reviewWeek by mutableStateOf<String?>(null)
    private var reviewRequest by mutableIntStateOf(0)
    private fun consumeReview(intent: Intent) {
        val date = intent.getStringExtra(WeeklyReview.EXTRA) ?: return
        intent.removeExtra(WeeklyReview.EXTRA)
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val today = com.qbiexyz.mypocketfinance.ui.today()
        val monday = runCatching { java.time.LocalDate.parse(date) }.getOrNull() ?: return
        if (monday.dayOfWeek != java.time.DayOfWeek.MONDAY || monday !in today.minusWeeks(6)..today) return
        reviewWeek = monday.toString()
        reviewRequest++
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Suppress financial previews in Recents without blocking normal in-app screenshots.
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        consumeCloudCallback(intent)
        quickEntryRequest = savedInstanceState?.getInt("quick_entry_request") ?: 0
        if (savedInstanceState == null) consumeReview(intent)
        if (savedInstanceState == null && intent.getBooleanExtra("quick_entry", false)) quickEntryRequest++
        if (intent.getBooleanExtra(PlanningReminders.EXTRA_OPEN_PLANNING, false)) planningRequest++
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent { PocketFinanceApp(viewModel, quickEntryRequest = quickEntryRequest, planningRequest = planningRequest,
            reviewRequest = reviewRequest, reviewWeek = reviewWeek) }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeCloudCallback(intent)
        setIntent(intent)
        consumeReview(intent)
        if (intent.getBooleanExtra("quick_entry", false)) quickEntryRequest++
        if (intent.getBooleanExtra(PlanningReminders.EXTRA_OPEN_PLANNING, false)) planningRequest++
    }
    private fun consumeCloudCallback(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW || intent.scheme != "pcloud-oauth") return
        val uri = intent.dataString ?: return
        intent.data = null
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) viewModel.finishCloudLogin(uri)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("quick_entry_request", quickEntryRequest)
        super.onSaveInstanceState(outState)
    }
}
