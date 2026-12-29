@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.content.ContextCompat
import com.qbiexyz.mypocketfinance.FinanceViewModel
import com.qbiexyz.mypocketfinance.investment.QuoteSyncSchedule
import com.qbiexyz.mypocketfinance.ai.AiQuery
import com.qbiexyz.mypocketfinance.ai.AiViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.planning.PlanningReminders
import java.time.YearMonth
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.launch

@Composable
fun PocketFinanceApp(vm: FinanceViewModel, quickEntryRequest: Int = 0, planningRequest: Int = 0,
    reviewRequest: Int = 0, reviewWeek: String? = null) {
    val context = LocalContext.current
    val entryPreferences = remember(context) { context.getSharedPreferences("entry_preferences", android.content.Context.MODE_PRIVATE) }
    var autoEntryKeyboard by remember { mutableStateOf(entryPreferences.getBoolean("auto_number_keyboard", true)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val reminders = remember(context) { PlanningReminders(context) }
    val weekly = remember(context) { com.qbiexyz.mypocketfinance.planning.WeeklyReview(context) }
    var notificationsEnabled by remember { mutableStateOf(reminders.enabled()) }
    var weeklyAvailable by remember { mutableStateOf(weekly.available()) }
    var weeklyDenied by rememberSaveable { mutableStateOf(false) }
    val weeklyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        weeklyDenied = !granted
        weeklyAvailable = weekly.available()
        weekly.schedule()
        notificationsEnabled = reminders.enabled()
    }
    var notificationHelp by remember { mutableStateOf(false) }
    fun openNotificationSettings() {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsEnabled = reminders.enabled()
        if (granted) {
            vm.refreshReminders()
            weeklyAvailable = weekly.available()
            weekly.schedule()
        } else notificationHelp = true
    }
    DisposableEffect(lifecycleOwner, reminders) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsEnabled = reminders.enabled()
                weeklyAvailable = weekly.available()
                weekly.schedule()
                vm.onBackupResume()
                vm.refreshReminders()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val snapshot = vm.loadedSnapshot.collectAsStateWithLifecycle().value
    if (snapshot == null) {
        PocketFinanceTheme {
            Surface(Modifier.fillMaxSize(), color = Ink) {
                Box(contentAlignment = androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() }
            }
        }
        return
    }
    val prefs = rememberFinancePreferences()
    var threshold by remember { mutableLongStateOf(prefs.threshold) }
    val undoInvestment by vm.undoInvestment.collectAsStateWithLifecycle()
    val ai: AiViewModel = viewModel()
    val aiState by ai.state.collectAsStateWithLifecycle()
    var review by rememberSaveable { mutableStateOf<ReviewDestination?>(null) }
    var reviewOverlay by rememberSaveable { mutableStateOf(false) }
    var weeklySettings by rememberSaveable { mutableStateOf(false) }
    var weeklyEnabled by remember { mutableStateOf(weekly.requested) }
    var aiOpen by rememberSaveable { mutableStateOf(false) }
    var aiSettings by rememberSaveable { mutableStateOf(false) }
    var aiStart by rememberSaveable { mutableStateOf(YearMonth.from(today()).toString()) }
    var aiEnd by rememberSaveable { mutableStateOf(YearMonth.from(today()).toString()) }
    var restoreRequest by rememberSaveable { mutableIntStateOf(0) }
    var reviewingPlanning by rememberSaveable { mutableStateOf(false) }
    var reviewOrigin by rememberSaveable { mutableIntStateOf(0) }
    var selectedRule by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDue by rememberSaveable { mutableStateOf<String?>(null) }
    var backupAttentionRequest by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(snapshot) { ai.invalidate(snapshot) }
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val localStatus by vm.local.collectAsStateWithLifecycle()
    val cloudJob by vm.cloudJob.collectAsStateWithLifecycle()
    val localSaving by vm.localSaving.collectAsStateWithLifecycle()
    val folder by vm.folder.collectAsStateWithLifecycle()
    val savingZip by vm.savingZip.collectAsStateWithLifecycle()
    val transfer by vm.transfer.collectAsStateWithLifecycle()
    val backupHealth by vm.backupHealth.collectAsStateWithLifecycle()
    val cloudConnected by vm.cloudConnected.collectAsStateWithLifecycle()
    val dailyBackupEnabled by vm.dailyBackupEnabled.collectAsStateWithLifecycle()
    val backupFiles by vm.backupFiles.collectAsStateWithLifecycle()
    val backupDetails by vm.backupDetails.collectAsStateWithLifecycle()
    val backupTime by vm.backupTime.collectAsStateWithLifecycle()
    val pendingImport by vm.pendingImport.collectAsStateWithLifecycle()
    val appUpdate by vm.appUpdate.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var monthText by rememberSaveable { mutableStateOf(YearMonth.from(today()).toString()) }
    val month = YearMonth.parse(monthText)
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var duplicateDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var transactionId by rememberSaveable { mutableStateOf<String?>(null) }
    var favoriteId by rememberSaveable { mutableStateOf<String?>(null) }
    var accountShortcutId by rememberSaveable { mutableStateOf<String?>(null) }
    var refundHistoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var entryExpanded by rememberSaveable { mutableStateOf(true) }
    var accountEditor by rememberSaveable { mutableStateOf<String?>(null) }
    var categoriesOpen by rememberSaveable { mutableStateOf(false) }
    var favoriteManager by rememberSaveable { mutableStateOf(false) }
    var quickNamesManager by rememberSaveable { mutableStateOf(false) }
    var trashOpen by rememberSaveable { mutableStateOf(false) }
    var route by rememberSaveable { mutableStateOf<TransactionRoute?>(null) }
    val transactionReturnPage = route?.origin
    var planningEntryKey by rememberSaveable { mutableIntStateOf(0) }
    val pageStates = rememberSaveableStateHolder()
    val planningToday = rememberLedgerToday()
    val dueCount = remember(snapshot, planningToday) { runCatching { PlanningProjection(snapshot).due(planningToday).size }.getOrDefault(0) }
    var investmentsOpen by rememberSaveable { mutableStateOf(false) }
    var investmentSymbol by rememberSaveable { mutableStateOf<String?>(null) }
    var investmentBuyAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var settlementAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var investmentEventId by rememberSaveable { mutableStateOf<String?>(null) }
    fun openInvestments(symbol: String? = null, buyAccount: String? = null, eventId: String? = null) {
        investmentEventId = eventId
        vm.dismissMessage()
        investmentSymbol = symbol
        investmentBuyAccountId = buyAccount
        investmentsOpen = true
    }
    var forecastOpen by rememberSaveable { mutableStateOf(false) }
    var billingCard by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedBillMonth by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedSettlementDate by rememberSaveable { mutableStateOf<String?>(null) }
    var editingBillMonth by rememberSaveable { mutableStateOf<String?>(null) }
    var reconciliationAccount by rememberSaveable { mutableStateOf<String?>(null) }
    var backupAction by rememberSaveable { mutableStateOf<String?>(null) }
    var handledQuickRequest by rememberSaveable { mutableIntStateOf(0) }
    var widgetEditor by rememberSaveable { mutableStateOf(false) }
    var actionPassword by remember { mutableStateOf("") }
    var deleteTransaction by remember { mutableStateOf<Transaction?>(null) }
    var pendingTransactionDelete by remember { mutableStateOf<String?>(null) }
    var deleteFavorite by remember { mutableStateOf<Favorite?>(null) }
    var pendingTransactionSave by rememberSaveable { mutableStateOf<EntryWrite?>(null) }
    var continueEntry by rememberSaveable { mutableStateOf(false) }
    var entrySequence by rememberSaveable { mutableIntStateOf(0) }
    var savedEntry by remember { mutableStateOf<Transaction?>(null) }
    var previousEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingPrevious by rememberSaveable { mutableStateOf<String?>(null) }
    val confirm = rememberConfirmationFeedback()
    LaunchedEffect(savedEntry) {
        if (savedEntry != null) {
            kotlinx.coroutines.delay(2800)
            savedEntry = null
        }
    }
    fun submit(tx: Transaction, addFavorite: Boolean, next: Boolean, afterSave: (() -> Unit)? = null) {
        continueEntry = next
        pendingTransactionSave = EntryWrite(tx.id, tx.updatedAt)
        val favorite = if (addFavorite) Favorite(UUID.randomUUID().toString(), tx.title, tx.type, tx.amountMinor,
            tx.fromAccountId, tx.toAccountId, tx.categoryId, tx.note) else null
        vm.saveTransaction(tx, favorite, afterSave, insertOnly = transactionId == null)
    }
    var pendingFavoriteSave by remember { mutableStateOf<Favorite?>(null) }
    var pendingAccountSave by remember { mutableStateOf<Account?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.readImport(uri)
    }
    val folderPicker = remember {
        object : ActivityResultContracts.OpenDocumentTree() {
            override fun createIntent(context: android.content.Context, input: android.net.Uri?): Intent =
                super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
    }
    val folderLauncher = rememberLauncherForActivityResult(folderPicker) { uri ->
        if (uri != null) vm.selectBackupFolder(uri)
    }
    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.previewZip(uri)
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.previewLocalBackup(uri, actionPassword)
        actionPassword = ""
    }
    fun newEntry(previous: Transaction? = null, fromWidget: Boolean = false) {
        vm.dismissMessage()
        accountShortcutId = null; refundHistoryId = null
        widgetEditor = fromWidget
        transactionId = null
        duplicateDraft = null
        favoriteId = null
        // Keep the confirmation anchored for the entire next draft. Never shift its fields on a timer.
        previousEntryId = previous?.id
        editor = "transaction"
    }
    fun templateFrom(tx: Transaction) {
        if (!canSaveTemplate(tx)) return
        vm.dismissMessage()
        duplicateDraft = LedgerJson.format.encodeToString(tx)
        transactionId = null; favoriteId = null; accountShortcutId = null; widgetEditor = false
        editor = "favorite"
    }
    fun duplicateTransaction(tx: Transaction) {
        duplicateDraft = LedgerJson.format.encodeToString(TransactionCopies.draft(tx, today()))
        transactionId = null; favoriteId = null; widgetEditor = false; editor = "duplicate"
        vm.dismissMessage()
    }
    fun newRefund(expense: Transaction) {
        duplicateDraft = LedgerJson.format.encodeToString(Refunds.draft(snapshot, expense, today()))
        transactionId = null; favoriteId = null; widgetEditor = false; editor = "refund"
        vm.dismissMessage()
    }
    fun leaveTransactions(destination: Int, resumeReconciliation: Boolean = false) {
        if (!resumeReconciliation && route?.resumeReconciliation == true) {
            pageStates.removeState("reconcile-${route?.account}")
        }
        route = null
        pageStates.removeState("transactions-drill")
        page = destination
    }
    fun reviewRecurring(rule: String? = null, due: String? = null) {
        reviewOrigin = page
        selectedRule = rule
        selectedDue = due
        reviewingPlanning = true
        pageStates.removeState("planning-$planningEntryKey")
        planningEntryKey++
        leaveTransactions(3)
    }
    fun editTransaction(tx: Transaction, bill: CardBill? = null) {
        vm.dismissMessage()
        transactionId = tx.id
        favoriteId = null
        duplicateDraft = null
        editingBillMonth = bill?.month
        accountShortcutId = null
        widgetEditor = false
        editor = "transaction"
    }
    fun inspect(target: ReviewItem) {
        when (target.kind) {
            ReviewKind.FUNDING -> forecastOpen = true
            ReviewKind.USD -> settlementAccountId = target.id
            ReviewKind.BILL -> billingCard = target.id
            ReviewKind.RECURRING -> reviewRecurring()
            ReviewKind.FOREIGN -> snapshot.transactions.find { it.id == target.id }?.let { editTransaction(it) }
        }
    }
    fun finishReview() {
        reviewingPlanning = false
        selectedRule = null
        selectedDue = null
        leaveTransactions(reviewOrigin)
    }
    BackHandler(reviewingPlanning && page == 3 && editor == null) { finishReview() }
    fun openTransactions(
        origin: Int, major: String? = null, account: String? = null, category: String? = null,
        period: MonthRange? = null, type: TransactionType? = null, query: AiQuery? = null, monthKey: String = monthText,
        resumeReconciliation: Boolean = false
    ) {
        pageStates.removeState("transactions-drill")
        route = TransactionRoute(origin, monthKey, major, account, category, period?.start?.toString(), period?.end?.toString(),
            query = query?.let { LedgerJson.format.encodeToString(it) }, totalsType = type,
            resumeReconciliation = resumeReconciliation)
        page = 1
    }
    fun returnFromTransactions() {
        val previous = route
        leaveTransactions(transactionReturnPage ?: 2, resumeReconciliation = previous?.resumeReconciliation == true)
        if (previous?.query != null) aiOpen = true
        if (previous?.resumeReconciliation == true) reconciliationAccount = previous.account
    }
    BackHandler(enabled = page == 1 && transactionReturnPage != null && editor == null && refundHistoryId == null) {
        returnFromTransactions()
    }
    LaunchedEffect(quickEntryRequest) {
        if (quickEntryRequest > handledQuickRequest) {
            handledQuickRequest = quickEntryRequest
            if (editor == null) newEntry(fromWidget = true)
        }
    }
    LaunchedEffect(reviewRequest) {
        if (reviewRequest > 0 && reviewWeek != null) {
            // Keep the current tab and its drafts. A new notification supersedes
            // the old read-only drill-down, even during a planning review.
            reviewingPlanning = false
            forecastOpen = false
            reviewOverlay = false
            weeklySettings = false
            pageStates.removeState("review")
            review = ReviewDestination(monday = reviewWeek)
        }
    }
    LaunchedEffect(planningRequest) {
        if (planningRequest > 0) {
            // A reminder opens pending items even when the user last viewed budgets or goals.
            pageStates.removeState("planning-$planningEntryKey")
            planningEntryKey++
            leaveTransactions(3)
        }
    }
    var reviewDefaults by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(message) {
        message?.let {
            if (it == FinanceViewModel.RESTORED) {
                snackbar.currentSnackbarData?.dismiss()
                if (snackbar.showSnackbar(it, "檢查偏好", withDismissAction = true,
                        duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) reviewDefaults = true
            } else snackbar.showSnackbar(it)
            vm.dismissMessage()
        }
    }
    LaunchedEffect(page) {
        // A contextual undo prompt must not cover actions on the next page.
        snackbar.currentSnackbarData?.takeIf { it.visuals.actionLabel in listOf("撤回", "修改") }?.dismiss()
    }
    LaunchedEffect(snapshot, pendingTransactionSave) {
        pendingTransactionDelete?.let { id ->
            if (snapshot.transactions.none { it.id == id } && snapshot.trash.any { it.transaction.id == id }) {
                val deleted = snapshot.trash.first { it.transaction.id == id }
                val deletionPage = page
                pendingTransactionDelete = null; deleteTransaction = null; editor = null; refundHistoryId = null
                snackbarScope.launch {
                    if (page != deletionPage) return@launch
                    snackbar.currentSnackbarData?.dismiss()
                    if (snackbar.showSnackbar("已移至垃圾桶", actionLabel = "撤回", withDismissAction = true, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                        vm.undoTransaction(deleted)
                    }
                }
            }
        }
        pendingTransactionSave?.let { receipt ->
            snapshot.transactions.find { it.id == receipt.id && it.updatedAt == receipt.updatedAt }?.let { saved ->
                val newTransaction = transactionId == null
                savedEntry = saved
                confirm()
                pendingTransactionSave = null
                editor = null
                duplicateDraft = null
                widgetEditor = false
                if (continueEntry) {
                    entrySequence++
                    newEntry(previous = saved)
                } else if (newTransaction && billingCard == null && refundHistoryId == null) {
                    snackbarScope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        if (snackbar.showSnackbar(EntryReceipt(saved)) == SnackbarResult.ActionPerformed &&
                            editor == null && vm.loadedSnapshot.value?.transactions?.any { it.id == saved.id } == true) {
                            transactionId = saved.id
                            favoriteId = null
                            editor = "transaction"
                        }
                    }
                }
                continueEntry = false
            }
        }
        pendingFavoriteSave?.let { saved ->
            if (snapshot.favorites.any { it == saved }) { pendingFavoriteSave = null; if (editor == "favorite") { editor = null; duplicateDraft = null; confirm() } }
        }
        pendingAccountSave?.let { saved ->
            if (snapshot.accounts.any { it == saved }) { pendingAccountSave = null; accountEditor = null }
        }
    }

    PocketFinanceTheme {
      AmountPrivacy {
        Scaffold(
            containerColor = Ink,
            snackbarHost = { SnackbarHost(snackbar) { data -> FinanceMessage(data, snapshot) } },
            bottomBar = {
                FinanceBottomBar(page, dueCount, backupHealth.needsAttention || localStatus.error != null,
                    expanded = entryExpanded || page > 1, onEntry = { newEntry() }) { index ->
                    if (index == 4 && (backupHealth.needsAttention || localStatus.error != null)) backupAttentionRequest++
                    if (index != page) confirm()
                    if (reviewingPlanning) {
                        reviewingPlanning = false
                        reviewOverlay = false
                        review = null
                        forecastOpen = false
                        selectedRule = null
                        selectedDue = null
                    }
                    if (route != null) leaveTransactions(index) else page = index
                }
            }
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().financePageMotion(page)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (page == 3 && reviewingPlanning) {
                    TextButton(onClick = ::finishReview, modifier = Modifier.testTag("return-to-review")) {
                        Icon(Icons.Default.ChevronLeft, null)
                        Text(when {
                            forecastOpen -> "返回資金預估"
                            review != null -> "返回財務回顧"
                            reviewOrigin == 2 -> "返回帳戶"
                            else -> "返回總覽與待核對項目"
                        })
                    }
                }
                pageStates.SaveableStateProvider(when {
                    page == 1 && transactionReturnPage != null -> "transactions-drill"
                    page == 3 -> "planning-$planningEntryKey"
                    else -> "tab-$page"
                }) {
                when (page) {
                    0 -> OverviewScreen(snapshot, month, { monthText = it.toString() },
                        onCreateAccount = { page = 2; accountEditor = "new" },
                        onSetup = { restoreRequest++; page = 4 },
                        onCategory = { major, category, period -> openTransactions(major = major, category = category, period = period, origin = 0) },
                        onEntryExpanded = { entryExpanded = it },
                        onTotals = { type, period -> openTransactions(origin = 0, period = period, type = type) },
                        thresholdMinor = threshold, onForecast = { forecastOpen = true },
                        onAi = { period ->
                            pageStates.removeState("assistant")
                            ai.reset(); aiStart = period.start.toString(); aiEnd = period.end.toString(); aiOpen = true
                        },
                        onReview = ::inspect,
                        onTrendMonth = { selected -> openTransactions(origin = 0, period = MonthRange(selected), monthKey = selected.toString()) },
                        onWeekly = { selected -> pageStates.removeState("review"); review = ReviewDestination.selected(selected) })
                    1 -> TransactionsScreen(snapshot,
                        route?.month?.let(YearMonth::parse) ?: month,
                        { if (route != null) route = route?.copy(month = it.toString()) else monthText = it.toString() },
                        route?.major, route?.account,
                        onBack = if (transactionReturnPage != null) ::returnFromTransactions else null,
                        initialQuery = remember(route?.query) { route?.query?.let { LedgerJson.format.decodeFromString<AiQuery>(it) } },
                        initialCategory = route?.category,
                        initialPeriod = route?.period,
                        onInvestment = { openInvestments(eventId = it) },
                        onDuplicate = ::duplicateTransaction,
                        onDelete = { vm.dismissMessage(); pendingTransactionDelete = null; deleteTransaction = it },
                        actionsEnabled = !busy,
                        onEntryExpanded = { entryExpanded = it },
                        onRefunds = { refundHistoryId = it.id },
                        onNewRefund = ::newRefund,
                        initialType = route?.totalsType,
                        onTemplate = ::templateFrom, highlightId = savedEntry?.id, recordedOnly = route?.recordedOnly == true,
                        backLabel = route?.backLabel ?: "返回總覽"
                    ) {
                        editTransaction(it)
                    }
                    2 -> AccountsScreen(snapshot, { accountEditor = it?.id ?: "new" }, { reconciliationAccount = it.id }, { openTransactions(account = it.id, origin = 2) },
                        thresholdMinor = threshold, onForecast = { forecastOpen = true },
                        onQuickEntry = { account ->
                            vm.dismissMessage(); accountShortcutId = account.id; transactionId = null; favoriteId = null; duplicateDraft = null; widgetEditor = false; editor = "account-shortcut"
                        }, actionsEnabled = !busy, onInvestments = { openInvestments() },
                        onBuy = { account -> openInvestments(buyAccount = account.id) },
                        onConfirmSettlements = { vm.dismissMessage(); settlementAccountId = it },
                        onCardStatement = { vm.dismissMessage(); billingCard = it })
                    3 -> PlanningScreen(
                        snapshot = snapshot, busy = busy, feedback = message,
                        onSaveRule = vm::saveRule, onConfirm = vm::confirmRecurring, onSkip = vm::skipRecurring, onUndoSkip = vm::undoSkipped,
                        onLink = vm::linkRecurring, onUnlink = vm::unlinkRecurring,
                        onReceipt = { text ->
                            snackbarScope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                snackbar.showSnackbar(text)
                            }
                        },
                        onSaveBudget = vm::saveBudget, onDeleteBudget = vm::deleteBudget, onCopyBudgets = vm::copyBudgets,
                        onSaveGoal = vm::saveGoal, onAllocate = vm::allocateGoal, onDeleteGoal = vm::deleteGoal,
                        notificationsEnabled = notificationsEnabled,
                        focusRuleId = selectedRule, focusDueDate = selectedDue,
                        onTransaction = { editTransaction(it) },
                        onBudgetTransactions = { budget ->
                            openTransactions(origin = 3, major = budget.major, type = TransactionType.EXPENSE, monthKey = budget.month)
                        },
                        onRequestNotifications = {
                            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else openNotificationSettings()
                        }
                    )
                    4 -> SettingsScreen(
                        thresholdMinor = threshold, onThreshold = { threshold = it; prefs.threshold = it },
                        snapshot = snapshot, restoreRequest = restoreRequest, health = backupHealth, backupFiles = backupFiles, busy = busy,
                        connected = cloudConnected, dailyEnabled = dailyBackupEnabled,
                        onCategories = { categoriesOpen = true }, onFavorites = { favoriteManager = true }, onQuickNames = { quickNamesManager = true },
                        onTrash = { vm.dismissMessage(); vm.refreshTrash(); trashOpen = true },
                        appUpdate = appUpdate, onCheckUpdate = vm::checkForUpdate, onDownloadUpdate = vm::downloadUpdate, onInstallUpdate = vm::installUpdate,
                        onImport = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                        onConnect = vm::connectPCloud, onDisconnect = vm::disconnectPCloud,
                        publicClientConfigured = com.qbiexyz.mypocketfinance.BuildConfig.PCLOUD_CLIENT_ID.isNotBlank(),
                        onSetup = vm::enableDailyBackup, onDisable = vm::disableDailyBackup,
                        onBackup = vm::backupNow, onListBackups = vm::refreshBackupFiles,
                        localStatus = localStatus, localSaving = localSaving, onSaveLocal = vm::saveLocal,
                        folder = folder, savingZip = savingZip, transfer = transfer, onTestBackup = vm::testBackup,
                        onPickFolder = { folderLauncher.launch(null) }, onForgetFolder = vm::forgetBackupFolder,
                        onSaveZip = vm::saveZip, onLatestZip = { vm.previewZip() },
                        onPickZip = { zipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                        onLocalVersion = vm::previewLocalVersion, cloudJob = cloudJob,
                        onRemoteRestore = vm::previewRemoteBackup,
                        onLocalRestore = { backupAction = "restore" },
                        onListLocalSafety = vm::refreshLocalSafetyCopy,
                        backupDetails = backupDetails, backupTimeMinutes = backupTime, onBackupTime = vm::setBackupTime,
                        backupAttentionRequest = backupAttentionRequest,
                        onAiSettings = { ai.reset(); aiSettings = true },
                        autoEntryKeyboard = autoEntryKeyboard, onAutoEntryKeyboard = {
                            autoEntryKeyboard = it
                            entryPreferences.edit().putBoolean("auto_number_keyboard", it).apply()
                        }
                    )
                }
                }
            }
        }

        review?.takeUnless { reviewingPlanning }?.let { destination ->
            pageStates.SaveableStateProvider("review") {
                key(destination) {
                    EditorSheet("財務回顧", { review = null }, actions = {
                        TextButton(onClick = { weeklySettings = true }, modifier = Modifier.testTag("weekly-settings")) { Text("週報提醒") }
                        MoneyVisibilityButton("tools-privacy")
                    }) {
                        FinanceReviewPanel(snapshot, planningToday, destination.monday, threshold,
                            onTransaction = { editTransaction(it) },
                            onInvestment = { openInvestments(it) }, onForecast = { forecastOpen = true },
                            onInvestmentEvent = { openInvestments(eventId = it) },
                            onReview = { reviewOverlay = true }, reviewPeriod = destination.period)
                    }
                }
            }
        }
        if (weeklySettings) WeeklySettingsDialog(weeklyEnabled, weeklyAvailable, weeklyDenied, {
            weeklyEnabled = it
            weekly.configure(it)
        }, {
            if (!weeklyDenied && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                weeklyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else openNotificationSettings()
        }, { weeklySettings = false })
        if (reviewOverlay && !reviewingPlanning) {
            val items = remember(snapshot, planningToday) { reviewItems(snapshot, planningToday, emptyList()) }
            if (items.isEmpty()) LaunchedEffect(Unit) { reviewOverlay = false }
            else ReviewSheet(items, { reviewOverlay = false }, ::inspect)
        }
        if (aiOpen && !aiSettings) pageStates.SaveableStateProvider("assistant") {
            AiAssistantSheet(snapshot, MonthRange(YearMonth.parse(aiStart), YearMonth.parse(aiEnd)), aiState,
            onClose = { ai.cancel(); aiOpen = false }, onSettings = { aiSettings = true },
            onAnalyze = { ai.analyze(snapshot, MonthRange(YearMonth.parse(aiStart), YearMonth.parse(aiEnd)), today()) },
            onAsk = { ai.ask(snapshot, it, MonthRange(YearMonth.parse(aiStart), YearMonth.parse(aiEnd)), today()) },
            onAdvisorAsk = ai::advisor, initialAdvisor = false,
            onAdvisorInvestment = { symbol ->
                openInvestments(symbol = symbol)
            },
            onFilter = { q ->
                val period = MonthRange(YearMonth.parse(q.startDate.take(7)), YearMonth.parse(q.endDate.take(7)))
                openTransactions(origin = 0, period = period, query = q)
                aiOpen = false
            },
            onTransaction = { tx -> vm.dismissMessage(); transactionId = tx.id; favoriteId = null; duplicateDraft = null; editor = "transaction" })
        }
        if (aiSettings) AiSettingsSheet(aiState, { ai.cancel(); aiSettings = false }, ai::save, ai::test, ai::clear)

        if (notificationHelp) AlertDialog(
            onDismissRequest = { notificationHelp = false }, title = { Text("開啟固定收支提醒") },
            text = { Text("通知尚未開啟，待確認項目仍會保留在規劃頁。可至系統設定允許通知。") },
            confirmButton = { TextButton(onClick = { notificationHelp = false; openNotificationSettings() }) { Text("前往通知設定") } },
            dismissButton = { TextButton(onClick = { notificationHelp = false }) { Text("稍後") } }
        )
        if (investmentsOpen) InvestmentSheet(snapshot, busy, message, { investmentsOpen = false }, vm::saveInvestment, vm::deleteInvestment,
            thresholdMinor = threshold, initialEventId = investmentEventId, initialSymbol = investmentSymbol, initialBuyAccountId = investmentBuyAccountId, onRefresh = { QuoteSyncSchedule.refresh(context) })
        undoInvestment?.let { event ->
            AlertDialog(onDismissRequest = { if (!busy) vm.dismissInvestmentUndo() },
                title = { Text("投資紀錄已刪除") },
                text = { Text("${event.date} · ${event.symbol} ${investmentKindLabel(event.kind)}") },
                confirmButton = { TextButton(onClick = vm::dismissInvestmentUndo, enabled = !busy) { Text("完成") } },
                dismissButton = { TextButton(onClick = vm::undoInvestmentDelete, enabled = !busy, modifier = Modifier.testTag("undo-investment")) { Text("復原") } })
        }
        if (forecastOpen && !reviewingPlanning) pageStates.SaveableStateProvider("forecast") {
            ForecastSheet(snapshot, planningToday, threshold, { forecastOpen = false },
                onCardStatement = { billingCard = it },
                onBillOccurrence = { id, monthKey -> requestedBillMonth = monthKey; billingCard = id },
                onSettlementDate = { id, date -> requestedSettlementDate = date; settlementAccountId = id },
                onRuleOccurrence = { id, due -> reviewRecurring(id, due) },
                onRecurring = { reviewRecurring() }) { settlementAccountId = it }
        }
        settlementAccountId?.let { id ->
            UsSettlementSheet(snapshot, id, planningToday, busy, message, { settlementAccountId = null; requestedSettlementDate = null },
                requestedDate = requestedSettlementDate, onConfirm = vm::confirmInvestmentSettlements)
        }
        billingCard?.let { id ->
            CardStatementSheet(snapshot, id, busy, message, { billingCard = null; editingBillMonth = null; requestedBillMonth = null },
                vm::saveCardSetup, vm::saveCardBill, vm::confirmCardBill, requestedMonth = requestedBillMonth,
                onForecast = {
                    billingCard = null
                    editingBillMonth = null
                    requestedBillMonth = null
                    forecastOpen = true
                },
                onStatementItem = { tx, bill -> editTransaction(tx, bill) }) { bill ->
                ForeignStatementItems(snapshot, bill) { tx -> editTransaction(tx, bill) }
            }
        }
        reconciliationAccount?.let { id ->
            val draftKey = "reconcile-$id"
            pageStates.SaveableStateProvider(draftKey) {
                ReconciliationSheet(snapshot, id, busy, message, {
                    pageStates.removeState(draftKey)
                    reconciliationAccount = null
                }, vm::reconcileAccount) { accountId ->
                    reconciliationAccount = null
                    openTransactions(account = accountId, origin = 2, resumeReconciliation = true)
                }
            }
        }
        refundHistoryId?.let { id ->
            RefundHistorySheet(snapshot, id, busy, { refundHistoryId = null }) { refund ->
                editTransaction(refund)
            }
        }
        if (editor != null && (editor != "account-shortcut" || snapshot.accounts.any { it.id == accountShortcutId && !it.archived })) {
            val original = snapshot.transactions.find { it.id == transactionId }
            val favorite = snapshot.favorites.find { it.id == favoriteId }
            val seed = if (editor == "duplicate" || editor == "refund" || editor == "favorite") duplicateDraft?.let { LedgerJson.format.decodeFromString<Transaction>(it) } else null
            key(editor, transactionId, favoriteId, seed?.id, accountShortcutId, entrySequence) {
                TransactionEditor(
                    snapshot = snapshot, original = original, favorite = favorite, favoriteOnly = editor == "favorite", ai = ai,
                    billingMonth = editingBillMonth.takeIf { billingCard != null && original?.foreignCard != null },
                    autoKeyboard = autoEntryKeyboard && editor in listOf("transaction", "account-shortcut") && transactionId == null && favoriteId == null, busy = busy, feedback = message,
                    accountShortcut = if (editor == "account-shortcut") snapshot.accounts.find { it.id == accountShortcutId && !it.archived } else null,
                    onClose = { editor = null; duplicateDraft = null; widgetEditor = false; editingPrevious = null; pendingTransactionSave = null; pendingFavoriteSave = null },
                    onSave = { tx, add -> submit(tx, add, false) },
                    onSaveAndContinue = { tx, add -> submit(tx, add, true) },
                    onCommitEntry = { tx, add, next, applyRules -> submit(tx, add, next, applyRules) },
                    onSaveFavorite = { item -> if (snapshot.favorites.any { it == item }) editor = null else { pendingFavoriteSave = item; vm.saveFavorite(item) } },
                    onDelete = { original?.let { pendingTransactionDelete = null; deleteTransaction = it } },
                    lastEntryMessage = previousEntryId?.takeIf { editor == "transaction" && original == null }
                        ?.let { previous -> snapshot.transactions.find { it.id == previous } }
                        ?.let { savedLabel(it, snapshot, LocalAmountsHidden.current) },
                    onEditPrevious = previousEntryId?.takeIf { editor == "transaction" && original == null }
                        ?.let { id -> { vm.dismissMessage(); editingPrevious = id } },
                    seed = seed, onDuplicate = ::duplicateTransaction,
                    onRefund = ::newRefund,
                    onCreateCategory = vm::saveCategory, onCreateAccount = vm::saveAccount
                )
            }
        }
        editingPrevious?.let { id ->
            PreviousTransactionEditor(id, snapshot, busy, message, { vm.dismissMessage(); editingPrevious = null },
                onSave = { before, changed -> vm.saveTransaction(changed, expectedOriginal = before) },
                onSaved = { saved -> editingPrevious = null; savedEntry = saved; confirm() })
        }
        deleteTransaction?.let { tx ->
            TrashConfirmation(tx, busy, message,
                cancel = { deleteTransaction = null; pendingTransactionDelete = null },
                confirm = { pendingTransactionDelete = tx.id; vm.deleteTransaction(tx.id) })
        }
        if (trashOpen) TrashSheet(snapshot, busy, message, { trashOpen = false }, vm::restoreTransaction)
        accountEditor?.let { id ->
            AccountEditor(snapshot, snapshot.accounts.find { it.id == id }, busy, message, { accountEditor = null; pendingAccountSave = null }) {
                if (snapshot.accounts.any { existing -> existing == it }) accountEditor = null
                else { pendingAccountSave = it; vm.saveAccount(it) }
            }
        }
        if (quickNamesManager) QuickNamesManager(snapshot.quickNames, busy, message, { quickNamesManager = false }, vm::saveQuickNames, snapshot)
        if (categoriesOpen) CategoryManager(snapshot, busy, message, { categoriesOpen = false }, vm::saveCategory, vm::renameMajorCategory)
        if (favoriteManager) FavoriteManager(snapshot.favorites, busy, { favoriteManager = false },
            { favoriteId = null; transactionId = null; duplicateDraft = null; editor = "favorite" },
            { favoriteId = it.id; transactionId = null; duplicateDraft = null; editor = "favorite" }, { deleteFavorite = it }, vm::moveFavorite)
        deleteFavorite?.let { favorite ->
            AlertDialog(onDismissRequest = { deleteFavorite = null }, title = { Text("刪除常用項目？") }, text = { Text("刪除「${favorite.title}」不會影響已記錄的交易。") },
                confirmButton = { TextButton(onClick = { vm.deleteFavorite(favorite.id); deleteFavorite = null }) { Text("刪除", color = Coral) } },
                dismissButton = { TextButton(onClick = { deleteFavorite = null }) { Text("取消") } })
        }
        if (backupAction != null) PasswordDialog(
            onDismiss = { backupAction = null },
            onContinue = { password ->
                actionPassword = password
                backupAction = null
                restoreLauncher.launch(arrayOf("*/*"))
            }
        )
        pendingImport?.let { LedgerImportConfirmation(it, busy, message, vm::cancelImport, vm::confirmImport) }
        if (reviewDefaults) AccountDefaultsSheet(snapshot, threshold, { reviewDefaults = false }) {
            threshold = it
            prefs.threshold = it
        }
      }
    }
}
