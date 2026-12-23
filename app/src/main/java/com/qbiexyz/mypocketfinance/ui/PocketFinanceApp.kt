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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
fun PocketFinanceApp(vm: FinanceViewModel, quickEntryRequest: Int = 0, planningRequest: Int = 0) {
    val context = LocalContext.current
    val entryPreferences = remember(context) { context.getSharedPreferences("entry_preferences", android.content.Context.MODE_PRIVATE) }
    var autoEntryKeyboard by remember { mutableStateOf(entryPreferences.getBoolean("auto_number_keyboard", true)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val reminders = remember(context) { PlanningReminders(context) }
    var notificationsEnabled by remember { mutableStateOf(reminders.enabled()) }
    var notificationHelp by remember { mutableStateOf(false) }
    fun openNotificationSettings() {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsEnabled = reminders.enabled()
        if (granted) vm.refreshReminders() else notificationHelp = true
    }
    DisposableEffect(lifecycleOwner, reminders) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsEnabled = reminders.enabled()
                vm.onBackupResume()
                vm.refreshReminders()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val prefs = rememberFinancePreferences()
    var threshold by remember { mutableLongStateOf(prefs.threshold) }
    val undoInvestment by vm.undoInvestment.collectAsStateWithLifecycle()
    val ai: AiViewModel = viewModel()
    val aiState by ai.state.collectAsStateWithLifecycle()
    var offlineTools by rememberSaveable { mutableStateOf(false) }
    var aiOpen by rememberSaveable { mutableStateOf(false) }
    var aiSettings by rememberSaveable { mutableStateOf(false) }
    var aiStart by rememberSaveable { mutableStateOf(YearMonth.from(today()).toString()) }
    var aiEnd by rememberSaveable { mutableStateOf(YearMonth.from(today()).toString()) }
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
    val dueCount = remember(snapshot, planningToday) { runCatching { Planning.pending(snapshot, planningToday).size }.getOrDefault(0) }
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
    var editingBillMonth by rememberSaveable { mutableStateOf<String?>(null) }
    var reconciliationAccount by rememberSaveable { mutableStateOf<String?>(null) }
    var backupAction by rememberSaveable { mutableStateOf<String?>(null) }
    var handledQuickRequest by rememberSaveable { mutableIntStateOf(0) }
    var widgetEditor by rememberSaveable { mutableStateOf(false) }
    var actionPassword by remember { mutableStateOf("") }
    var deleteTransaction by remember { mutableStateOf<Transaction?>(null) }
    var pendingTransactionDelete by remember { mutableStateOf<String?>(null) }
    var deleteFavorite by remember { mutableStateOf<Favorite?>(null) }
    var pendingTransactionSave by remember { mutableStateOf<Transaction?>(null) }
    var continueEntry by rememberSaveable { mutableStateOf(false) }
    var entrySequence by rememberSaveable { mutableIntStateOf(0) }
    fun submit(tx: Transaction, addFavorite: Boolean, next: Boolean) {
        continueEntry = next
        pendingTransactionSave = tx
        val favorite = if (addFavorite) Favorite(UUID.randomUUID().toString(), tx.title, tx.type, tx.amountMinor,
            tx.fromAccountId, tx.toAccountId, tx.categoryId, tx.note) else null
        vm.saveTransaction(tx, favorite)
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
    fun newEntry(favorite: Favorite? = null, fromWidget: Boolean = false) {
        vm.dismissMessage()
        accountShortcutId = null; refundHistoryId = null
        widgetEditor = fromWidget
        transactionId = null
        duplicateDraft = null
        favoriteId = favorite?.id
        editor = "transaction"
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
    fun leaveTransactions(destination: Int) {
        route = null
        pageStates.removeState("transactions-drill")
        page = destination
    }
    fun openTransactions(major: String? = null, account: String? = null, origin: Int, category: String? = null, period: MonthRange? = null) {
        pageStates.removeState("transactions-drill")
        route = TransactionRoute(origin, monthText, major, account, category, period?.start?.toString(), period?.end?.toString())
        page = 1
    }
    fun returnFromTransactions() {
        val fromAi = route?.query != null
        leaveTransactions(transactionReturnPage ?: 2)
        if (fromAi) aiOpen = true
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
    LaunchedEffect(planningRequest) {
        if (planningRequest > 0) {
            // A reminder opens pending items even when the user last viewed budgets or goals.
            pageStates.removeState("planning-$planningEntryKey")
            planningEntryKey++
            leaveTransactions(3)
        }
    }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.dismissMessage() }
    }
    LaunchedEffect(page) {
        // A contextual undo prompt must not cover actions on the next page.
        snackbar.currentSnackbarData?.takeIf { it.visuals.actionLabel in listOf("撤回", "修改") }?.dismiss()
    }
    LaunchedEffect(snapshot) {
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
        pendingTransactionSave?.let { saved ->
            if (snapshot.transactions.any { it == saved }) {
                val newTransaction = transactionId == null
                pendingTransactionSave = null
                editor = null
                duplicateDraft = null
                widgetEditor = false
                if (continueEntry) {
                    entrySequence++
                    newEntry()
                } else if (newTransaction && billingCard == null && refundHistoryId == null) {
                    snackbarScope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        if (snackbar.showSnackbar("已記帳", "修改", withDismissAction = true, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed &&
                            editor == null && vm.snapshot.value.transactions.any { it.id == saved.id }) {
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
            if (snapshot.favorites.any { it == saved }) { pendingFavoriteSave = null; if (editor == "favorite") editor = null }
        }
        pendingAccountSave?.let { saved ->
            if (snapshot.accounts.any { it == saved }) { pendingAccountSave = null; accountEditor = null }
        }
    }

    PocketFinanceTheme {
      AmountPrivacy {
        val format = moneyFormatter()
        Scaffold(
            containerColor = Ink,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                FinanceNavigation(page, dueCount, (backupHealth.needsAttention || localStatus.error != null)) { index ->
                    if (index == 4 && (backupHealth.needsAttention || localStatus.error != null)) backupAttentionRequest++
                    if (route != null) leaveTransactions(index) else page = index
                }
            },
            floatingActionButton = {
                if (page <= 1) ExtendedFloatingActionButton(
                    onClick = { newEntry() }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("記一筆") },
                    expanded = page == 0 || entryExpanded, shape = if (page == 1 && !entryExpanded) CircleShape else FloatingActionButtonDefaults.extendedFabShape,
                    modifier = Modifier.testTag("entry-fab").semantics { contentDescription = "記一筆"; stateDescription = if (page == 0 || entryExpanded) "展開" else "收合" },
                    containerColor = Accent, contentColor = Ink
                )
            }
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                pageStates.SaveableStateProvider(when {
                    page == 1 && transactionReturnPage != null -> "transactions-drill"
                    page == 3 -> "planning-$planningEntryKey"
                    else -> "tab-$page"
                }) {
                when (page) {
                    0 -> OverviewScreen(snapshot, month, { monthText = it.toString() }, ::newEntry,
                        { page = 4 }, { major, category, period -> openTransactions(major = major, category = category, period = period, origin = 0) },
                        thresholdMinor = threshold, onForecast = { forecastOpen = true },
                        onAi = { period ->
                            pageStates.removeState("assistant")
                            ai.reset(); aiStart = period.start.toString(); aiEnd = period.end.toString(); aiOpen = true
                        },
                        onReview = { target ->
                            when (target.kind) {
                                ReviewKind.FUNDING -> { forecastOpen = true }
                                ReviewKind.USD -> { page = 2; settlementAccountId = target.id }
                                ReviewKind.BILL -> { page = 2; billingCard = target.id }
                                ReviewKind.RECURRING -> {
                                    pageStates.removeState("planning-$planningEntryKey")
                                    planningEntryKey++
                                    leaveTransactions(3)
                                }
                                ReviewKind.FOREIGN -> {
                                    vm.dismissMessage(); transactionId = target.id; favoriteId = null; duplicateDraft = null
                                    accountShortcutId = null; widgetEditor = false; editor = "transaction"
                                }
                            }
                        },
                        onWeekly = { offlineTools = true })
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
                        initialType = if (transactionReturnPage == 3) TransactionType.EXPENSE else null,
                        backLabel = if (route?.query != null) "返回問帳本" else when (transactionReturnPage) { 3 -> "返回規劃"; 2 -> "返回帳戶"; else -> "返回總覽" }
                    ) {
                        transactionId = it.id; favoriteId = null; editor = "transaction"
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
                        onSaveBudget = vm::saveBudget, onDeleteBudget = vm::deleteBudget, onCopyBudgets = vm::copyBudgets,
                        onSaveGoal = vm::saveGoal, onAllocate = vm::allocateGoal, onDeleteGoal = vm::deleteGoal,
                        notificationsEnabled = notificationsEnabled,
                        onTransaction = { transaction ->
                            vm.dismissMessage(); transactionId = transaction.id; favoriteId = null; duplicateDraft = null; accountShortcutId = null; widgetEditor = false; editor = "transaction"
                        },
                        onBudgetTransactions = { budget ->
                            openTransactions(major = budget.major, origin = 3)
                            route = route?.copy(month = budget.month)
                        },
                        onRequestNotifications = {
                            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else openNotificationSettings()
                        }
                    )
                    4 -> SettingsScreen(
                        thresholdMinor = threshold, onThreshold = { threshold = it; prefs.threshold = it },
                        snapshot = snapshot, backupStatus = backupHealth.details, health = backupHealth, backupFiles = backupFiles, busy = busy,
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

        if (offlineTools) EditorSheet("本機分析", { offlineTools = false }, actions = { MoneyVisibilityButton("tools-privacy") }) {
            FinancialAdvisorPanel(snapshot, com.qbiexyz.mypocketfinance.ai.AiUiState(), {}, null,
                onTransaction = { tx ->
                    vm.dismissMessage()
                    transactionId = tx.id
                    favoriteId = null
                    editor = "transaction"
                },
                onInvestment = { symbol -> openInvestments(symbol) }, asOf = planningToday)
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
                openTransactions(origin = 0, period = period)
                route = route?.copy(query = LedgerJson.format.encodeToString(q))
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
        if (forecastOpen) ForecastSheet(snapshot, planningToday, threshold, { forecastOpen = false }) {
            forecastOpen = false
            settlementAccountId = it
        }
        settlementAccountId?.let { id ->
            UsSettlementSheet(snapshot, id, planningToday, busy, message, { settlementAccountId = null },
                vm::confirmInvestmentSettlements)
        }
        billingCard?.let { id ->
            CardStatementSheet(snapshot, id, busy, message, { billingCard = null; editingBillMonth = null },
                vm::saveCardSetup, vm::saveCardBill, vm::confirmCardBill) { bill ->
                ForeignStatementItems(snapshot, bill) { tx ->
                    vm.dismissMessage(); transactionId = tx.id; favoriteId = null; duplicateDraft = null
                    editingBillMonth = bill.month; accountShortcutId = null; widgetEditor = false; editor = "transaction"
                }
            }
        }
        reconciliationAccount?.let { id ->
            ReconciliationSheet(snapshot, id, busy, message, { reconciliationAccount = null }, vm::reconcileAccount) { accountId ->
                reconciliationAccount = null; openTransactions(account = accountId, origin = 2)
            }
        }
        refundHistoryId?.let { id ->
            RefundHistorySheet(snapshot, id, busy, { refundHistoryId = null }) { refund ->
                vm.dismissMessage(); transactionId = refund.id; favoriteId = null; duplicateDraft = null; editor = "transaction"
            }
        }
        if (editor != null && (editor != "account-shortcut" || snapshot.accounts.any { it.id == accountShortcutId && !it.archived })) {
            val original = snapshot.transactions.find { it.id == transactionId }
            val favorite = snapshot.favorites.find { it.id == favoriteId }
            val seed = if (editor == "duplicate" || editor == "refund") duplicateDraft?.let { LedgerJson.format.decodeFromString<Transaction>(it) } else null
            key(editor, transactionId, favoriteId, seed?.id, accountShortcutId, entrySequence) {
                TransactionEditor(
                    snapshot = snapshot, original = original, favorite = favorite, favoriteOnly = editor == "favorite", ai = ai,
                    billingMonth = editingBillMonth.takeIf { billingCard != null && original?.foreignCard != null },
                    autoKeyboard = autoEntryKeyboard && editor in listOf("transaction", "account-shortcut") && transactionId == null && favoriteId == null, busy = busy, feedback = message,
                    accountShortcut = if (editor == "account-shortcut") snapshot.accounts.find { it.id == accountShortcutId && !it.archived } else null,
                    onClose = { editor = null; duplicateDraft = null; widgetEditor = false; pendingTransactionSave = null; pendingFavoriteSave = null },
                    onSave = { tx, add -> submit(tx, add, false) },
                    onSaveAndContinue = { tx, add -> submit(tx, add, true) },
                    onSaveFavorite = { item -> if (snapshot.favorites.any { it == item }) editor = null else { pendingFavoriteSave = item; vm.saveFavorite(item) } },
                    onDelete = { original?.let { pendingTransactionDelete = null; deleteTransaction = it } },
                    seed = seed, onDuplicate = ::duplicateTransaction,
                    onRefund = ::newRefund,
                    onCreateCategory = vm::saveCategory, onCreateAccount = vm::saveAccount
                )
            }
        }
        deleteTransaction?.let { tx ->
            AlertDialog(
                onDismissRequest = { if (!busy) { deleteTransaction = null; pendingTransactionDelete = null } }, title = { Text("移至垃圾桶？") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${tx.date}・${tx.title}\nNT$ ${format(tx.amountMinor)}\n\n${if (tx.splits.isNotEmpty()) "整筆交易與 ${tx.splits.size} 筆拆分會一起移入垃圾桶。\n" else ""}原消費若有退款，會連同退款整組移入垃圾桶，並可整組復原。可在 30 天內還原，期限到後會永久移除。帳戶餘額與報表會一併更新。")
                    message?.let { Text(it, color = Coral) }
                } },
                confirmButton = { TextButton(onClick = { pendingTransactionDelete = tx.id; vm.deleteTransaction(tx.id) }, enabled = !busy, modifier = Modifier.testTag("confirm-trash-delete")) { Text("移至垃圾桶", color = Coral) } },
                dismissButton = { TextButton(onClick = { deleteTransaction = null; pendingTransactionDelete = null }, enabled = !busy) { Text("保留") } }
            )
        }
        if (trashOpen) TrashSheet(snapshot, busy, message, { trashOpen = false }, vm::restoreTransaction)
        accountEditor?.let { id ->
            AccountEditor(snapshot, snapshot.accounts.find { it.id == id }, busy, message, { accountEditor = null; pendingAccountSave = null }) {
                if (snapshot.accounts.any { existing -> existing == it }) accountEditor = null
                else { pendingAccountSave = it; vm.saveAccount(it) }
            }
        }
        if (quickNamesManager) QuickNamesManager(snapshot.quickNames, busy, message, { quickNamesManager = false }, vm::saveQuickNames)
        if (categoriesOpen) CategoryManager(snapshot, busy, message, { categoriesOpen = false }, vm::saveCategory, vm::renameMajorCategory)
        if (favoriteManager) FavoriteManager(snapshot.favorites, busy, { favoriteManager = false },
            { favoriteId = null; transactionId = null; editor = "favorite" },
            { favoriteId = it.id; transactionId = null; editor = "favorite" }, { deleteFavorite = it }, vm::moveFavorite)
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
        pendingImport?.let { preview ->
            AlertDialog(
                onDismissRequest = { if (!busy) vm.cancelImport() },
                title = { Text(if (preview.isRestore) "確認還原帳本" else "確認匯入帳本") },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        preview.comparison?.let {
                            Text(it, color = Caution, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("restore-comparison"))
                            HorizontalDivider()
                        }
                        Text(if (LocalAmountsHidden.current) preview.maskedSummary else preview.summary)
                        message?.let { Text(it, color = Coral) }
                        if (preview.isRestore) Text("確認後，這份備份將取代目前的全部帳本、規劃與對帳資料。App 會先保留目前帳本的安全副本。", color = Coral)
                        else Text("原始 Google Sheet 會保留。匯入後請再核對筆數、金額、分類、餘額與卡債。", color = Muted)
                    }
                },
                confirmButton = { Button(onClick = vm::confirmImport, enabled = !busy) { Text(if (preview.isRestore) "確認替換帳本" else "確認匯入") } },
                dismissButton = { TextButton(onClick = vm::cancelImport, enabled = !busy) { Text("取消") } }
            )
        }
      }
    }
}
