package com.qbiexyz.mypocketfinance

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.qbiexyz.mypocketfinance.backup.*
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.*
import com.qbiexyz.mypocketfinance.update.*
import com.qbiexyz.mypocketfinance.planning.PlanningReminders
import com.qbiexyz.mypocketfinance.investment.QuoteSyncSchedule
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.time.Instant
import java.io.File
import java.time.YearMonth
import java.util.UUID

data class ImportPreview(val summary: String, val isRestore: Boolean, val maskedSummary: String = summary, val comparison: String? = null)
data class AppUpdateUiState(
    val currentVersion: String, val checking: Boolean = false, val downloading: Boolean = false,
    val progress: Int = 0, val release: AppRelease? = null, val ready: Boolean = false,
    val message: String? = null
)

class FinanceViewModel @JvmOverloads constructor(application: Application, private val backup: BackupManager = BackupManager(application)) : AndroidViewModel(application) {
    private val repository = LedgerRepository.get(application)
    private val safety = SafetyStore(application)
    private val updater = AppUpdater(application)
    private val reminders = PlanningReminders(application)
    private val _appUpdate = MutableStateFlow(AppUpdateUiState(updater.currentVersion))
    val appUpdate = _appUpdate.asStateFlow()
    private var updateFile: File? = null
    // A restored editor must not see an empty placeholder as a deletion.
    val loadedSnapshot: StateFlow<LedgerSnapshot?> =
        repository.snapshots.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val snapshot = loadedSnapshot.filterNotNull().stateIn(viewModelScope, SharingStarted.Eagerly, LedgerSnapshot())
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _backupHealth = MutableStateFlow(backup.health())
    val backupHealth = _backupHealth.asStateFlow()
    private val _backupStatus = MutableStateFlow(_backupHealth.value.details)
    @Volatile private var listedGeneration: String? = null
    private fun invalidateCloudList() {
        _backupDetails.value = emptyMap()
        _backupFiles.value = _backupFiles.value.filter { it == LOCAL_SAFETY }
    }
    private fun refreshBackupStatus() {
        val health = backup.health()
        if (listedGeneration != backup.archiveGeneration()) invalidateCloudList()
        _backupHealth.value = health
        _backupStatus.value = health.details
    }
    val backupStatus = _backupStatus.asStateFlow()
    private val _cloudConnected = MutableStateFlow(backup.connected())
    val cloudConnected = _cloudConnected.asStateFlow()
    private val _dailyBackupEnabled = MutableStateFlow(backup.dailyEnabled())
    val dailyBackupEnabled = _dailyBackupEnabled.asStateFlow()
    private val _backupFiles = MutableStateFlow<List<String>>(emptyList())
    val backupFiles = _backupFiles.asStateFlow()
    private val _backupDetails = MutableStateFlow<Map<String, BackupFileInfo>>(emptyMap())
    val backupDetails = _backupDetails.asStateFlow()
    private val _backupTime = MutableStateFlow(backup.timeMinutes())
    val backupTime = _backupTime.asStateFlow()
    private val _pendingImport = MutableStateFlow<ImportPreview?>(null)
    val pendingImport = _pendingImport.asStateFlow()
    private var candidate: LedgerSnapshot? = null
    private var previewCurrent: LedgerSnapshot? = null
    private val operations = Mutex()
    private val history = LocalHistory(application)
    private val _local = MutableStateFlow(LocalStatus())
    val local = _local.asStateFlow()
    private val folderStore = FolderBackup(application)
    private val _folder = MutableStateFlow(folderStore.status())
    internal val folder = _folder.asStateFlow()
    private val _savingZip = MutableStateFlow(false)
    val savingZip = _savingZip.asStateFlow()
    private val foreground = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    internal val transfer = BackupDiagnostics.progress
    private val _cloudJob = MutableStateFlow<String?>(null)
    val cloudJob = _cloudJob.asStateFlow()
    private val _localSaving = MutableStateFlow(false)
    val localSaving = _localSaving.asStateFlow()

    private fun cloudAction(label: String, block: suspend () -> String?) {
        if (!_cloudJob.compareAndSet(null, label)) return
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { block() }?.let { _message.value = it } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _message.value = if (failure is IllegalStateException || failure is IllegalArgumentException)
                    failure.message ?: "操作未完成" else BackupManager.friendlyFailure(failure)
            } finally {
                _cloudConnected.value = backup.connected()
                _dailyBackupEnabled.value = backup.dailyEnabled()
                _backupTime.value = backup.timeMinutes()
                refreshBackupStatus()
                _cloudJob.value = null
            }
        }
    }

    fun saveLocal() {
        if (!_localSaving.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _message.value = if (history.capture()) "本機備份已驗證" else
                    if (history.status().files.isEmpty()) "尚無帳本可備份" else "本機已有相同版本"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _message.value = "本機備份未完成，請檢查可用空間" }
            finally { _local.value = history.status(); _localSaving.value = false }
        }
    }

    fun selectBackupFolder(uri: Uri) = action {
        try {
            folderStore.select(uri)
            _message.value = "已選擇資料夾，按「另存到手機」才會寫入 ZIP"
        } finally { _folder.value = folderStore.status() }
    }

    fun forgetBackupFolder() = action {
        try {
            folderStore.forget()
            _message.value = "已取消資料夾授權，原有 ZIP 仍保留"
        } finally { _folder.value = folderStore.status() }
    }

    fun saveZip() {
        if (!_savingZip.compareAndSet(false, true)) return
        action {
            try {
                val current = repository.snapshot()
                check(current.hasLedger()) { "尚無帳本可另存" }
                folderStore.save(current)
                _message.value = "手機 ZIP 已另存並讀回驗證"
            } finally {
                _folder.value = folderStore.status()
                _savingZip.value = false
            }
        }
    }

    fun previewZip(uri: Uri? = null) = action {
        try { preparePreview(if (uri == null) folderStore.readLatest() else folderStore.read(uri), true, "手機資料夾 ZIP") }
        finally { _folder.value = folderStore.status() }
    }

    fun previewLocalVersion(name: String) = action { preparePreview(history.read(name), true, "App 內本機備份") }

    init {
        backup.schedule()
        LocalHistory.schedule(application)
        viewModelScope.launch(Dispatchers.IO) {
            snapshot.collect { if (it.hasLedger()) LocalHistory.onChange(application) }
        }
        reminders.schedule(); reminders.enqueueCheck()
        viewModelScope.launch(Dispatchers.IO) {
            merge(backup.changes(), foreground).conflate().collectLatest {
                do {
                    refreshBackupStatus()
                    val wait = backup.nextStatusDelay() ?: break
                    delay(wait)
                } while (isActive)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            merge(history.changes(), foreground).conflate().collect {
                _local.value = history.status()
                _folder.value = folderStore.status()
            }
        }
    }
    fun dismissMessage() { _message.value = null }
    fun onBackupResume() {
        foreground.tryEmit(Unit)
        backup.enqueueCatchUp()
    }

    fun refreshReminders() {
        reminders.enqueueCheck()
        action {
            repository.pruneTrash()
            startClosingPrices()
        }
    }
    private suspend fun startClosingPrices() {
        repository.activateClosingPrices(java.time.LocalDate.now(QuoteSyncSchedule.taipei))
        val app = getApplication<Application>()
        QuoteSyncSchedule.schedule(app)
        QuoteSyncSchedule.enqueueRefresh(app)
    }
    fun refreshTrash() = action { repository.snapshot() }
    private fun action(block: suspend () -> Unit) {
        viewModelScope.launch {
            operations.withLock {
                _busy.value = true
                try { withContext(Dispatchers.IO) { block() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    _message.value = when (error) {
                        is IllegalArgumentException, is IllegalStateException -> error.message ?: "操作未完成"
                        else -> BackupManager.friendlyFailure(error)
                    }
                } finally {
                    _cloudConnected.value = backup.connected()
                    _dailyBackupEnabled.value = backup.dailyEnabled()
                    refreshBackupStatus()
                    _backupTime.value = backup.timeMinutes()
                    _busy.value = false
                }
            }
        }
    }
    fun saveTransaction(tx: Transaction, favorite: Favorite? = null, afterSave: (() -> Unit)? = null,
                        expectedOriginal: Transaction? = null, insertOnly: Boolean = false) = action {
        repository.mutate { old ->
            if (insertOnly) require(old.transactions.none { it.id == tx.id }) {
                "這筆交易已儲存，請關閉表單後到交易頁核對。"
            }
            if (expectedOriginal != null) {
                require(tx.id == expectedOriginal.id && old.transactions.any { it == expectedOriginal }) {
                    "上一筆已變更或刪除，請返回後重新確認。"
                }
            }
            old.copy(transactions = old.transactions.filterNot { it.id == tx.id } + tx,
                favorites = if (favorite != null) old.favorites + favorite else old.favorites)
        }
        afterSave?.invoke()
        backup.enqueueCatchUp()
    }
    fun saveInvestment(event: InvestmentEvent) = action {
        repository.mutate { old ->
            val existing = old.investments.find { it.id == event.id }
            if (event.bankAccountId != null && event.bankAccountId != existing?.bankAccountId) {
                require(old.accounts.any { it.id == event.bankAccountId && it.kind == AccountKind.BANK && !it.archived }) { "請選擇使用中的交割銀行帳戶" }
            }
            val events = if (existing == null) old.investments + event
                else old.investments.map { if (it.id == event.id) event else it }
            old.copy(investments = events)
        }
        if (event.us == null || event.kind == InvestmentKind.BUY || event.kind == InvestmentKind.SELL) startClosingPrices()
        backup.enqueueCatchUp()
    }
    fun confirmInvestmentSettlements(confirmations: List<UsSettlementConfirmation>) = action {
        _message.value = null
        repository.mutate { confirmUsSettlements(it, confirmations) }
        backup.enqueueCatchUp()
    }
    // Keep the exact order (including same-day ties) until the next investment change.
    private val _undoInvestment = MutableStateFlow<InvestmentEvent?>(null)
    val undoInvestment = _undoInvestment.asStateFlow()
    private var beforeDelete: List<InvestmentEvent>? = null
    fun dismissInvestmentUndo() {
        _undoInvestment.value = null
        beforeDelete = null
    }
    fun undoInvestmentDelete() = action {
        val event = _undoInvestment.value ?: return@action
        val original = beforeDelete ?: return@action
        repository.mutate { snapshot ->
            require(snapshot.investments == original.filterNot { it.id == event.id }) { "投資紀錄已變更，無法直接復原" }
            snapshot.copy(investments = original)
        }
        dismissInvestmentUndo()
        backup.enqueueCatchUp()
        QuoteSyncSchedule.enqueueRefresh(getApplication<Application>())
    }
    fun deleteInvestment(id: String) = action {
        var original = emptyList<InvestmentEvent>()
        repository.mutate { old ->
            require(old.investments.any { it.id == id }) { "投資紀錄已不存在" }
            original = old.investments
            old.copy(investments = old.investments.filterNot { it.id == id })
        }
        beforeDelete = original
        _undoInvestment.value = original.single { it.id == id }
        QuoteSyncSchedule.enqueueRefresh(getApplication<Application>())
        backup.enqueueCatchUp()
    }
    fun deleteTransaction(id: String) = action {
        repository.mutate { Trash.delete(it, id) }
        backup.enqueueCatchUp()
        reminders.enqueueCheck()
    }
    fun restoreTransaction(id: String) = action {
        repository.mutate { Trash.restore(it, id) }
        backup.enqueueCatchUp()
        reminders.enqueueCheck()
    }
    fun undoTransaction(deleted: DeletedTransaction) = action {
        repository.mutate { Trash.undo(it, deleted) }
        backup.enqueueCatchUp()
        reminders.enqueueCheck()
    }
    fun saveAccount(account: Account) = action {
        repository.mutate { old ->
            val existing = old.accounts.find { it.id == account.id }
            if (existing != null && existing.kind != account.kind) require((old.transactions + old.trash.map { it.transaction }).none { it.fromAccountId == account.id || it.toAccountId == account.id }) { "已有交易或垃圾桶紀錄的帳戶不能更改類型" }
            old.copy(accounts = old.accounts.filterNot { it.id == account.id } + account)
        }
    }
    fun saveCategory(category: Category) = action {
        repository.mutate { old ->
            val categories = if (old.categories.any { it.id == category.id }) {
                old.categories.map { if (it.id == category.id) category else it }
            } else old.categories + category
            old.copy(categories = categories)
        }
    }
    fun renameMajorCategory(original: String, name: String) = action {
        val target = name.trim()
        repository.mutate { old ->
            require(target.isNotEmpty()) { "請輸入大分類名稱。" }
            require(old.categories.any { it.major == original }) { "找不到這個大分類，請重新開啟分類管理。" }
            require(target == original || old.categories.none { it.major == target }) { "這個大分類名稱已存在，請使用其他名稱。" }
            // Categories keep their identity, including archived children. Transactions and
            // favorites continue to reference the same IDs; financial values are untouched.
            // A major's budgets follow an explicit whole-group rename as well.
            val budgets = old.planning.budgets.map { if (it.major == original) it.copy(major = target) else it }
            require(budgets.map { it.month to it.major }.distinct().size == budgets.size) { "新名稱已有同月份預算，請先處理預算再改名。" }
            old.copy(categories = old.categories.map { if (it.major == original) it.copy(major = target) else it },
                planning = old.planning.copy(budgets = budgets))
        }
        backup.enqueueCatchUp()
    }
    fun saveFavorite(favorite: Favorite) = action {
        repository.mutate { old -> old.copy(favorites = if (old.favorites.any { it.id == favorite.id }) old.favorites.map { if (it.id == favorite.id) favorite else it } else old.favorites + favorite) }
        backup.enqueueCatchUp()
    }
    fun moveFavorite(id: String, direction: Int) = action {
        require(direction != 0)
        repository.mutate { old ->
            val items = old.favorites.toMutableList()
            val index = items.indexOfFirst { it.id == id }
            require(index >= 0 && index + direction in items.indices) { "常用項目已變更，請重新排序。" }
            items.add(index + direction, items.removeAt(index))
            old.copy(favorites = items)
        }
        backup.enqueueCatchUp()
    }
    fun deleteFavorite(id: String) = action { repository.mutate { it.copy(favorites = it.favorites.filterNot { f -> f.id == id }) } }
    fun saveQuickNames(names: List<String>) = action {
        repository.mutate { it.copy(quickNames = names.map(String::trim)) }
        backup.enqueueCatchUp()
    }
    private fun planningAction(transform: (LedgerSnapshot) -> LedgerSnapshot) = action {
        repository.mutate(transform)
        backup.enqueueCatchUp()
        reminders.enqueueCheck()
    }
    fun saveRule(rule: RecurringRule) = planningAction { Planning.saveRule(it, rule) }
    fun confirmRecurring(ruleId: String, dueDate: String, amountMinor: Long, transactionDate: String) = planningAction {
        Planning.confirm(it, ruleId, dueDate, amountMinor, transactionDate)
    }
    fun linkRecurring(item: DueOccurrence, review: RecurringMatch) = planningAction { Planning.link(it, item, review) }
    fun unlinkRecurring(occurrence: RecurringOccurrence) = planningAction { Planning.unlink(it, occurrence) }
    fun skipRecurring(ruleId: String, dueDate: String) = planningAction { Planning.skip(it, ruleId, dueDate) }
    fun undoSkipped(ruleId: String, dueDate: String) = planningAction { Planning.undoSkip(it, ruleId, dueDate) }
    fun saveBudget(budget: MonthlyBudget) = planningAction { Planning.saveBudget(it, budget) }
    fun saveCardSetup(setup: CardBillingSetup) = planningAction { CardStatements.saveSetup(it, setup) }
    fun saveCardBill(bill: CardBill, expected: CardBill?) = planningAction { CardStatements.saveBill(it, bill, expected) }
    fun confirmCardBill(bill: CardBill, review: CardPaymentReview) = planningAction { CardStatements.confirm(it, bill, review) }
    fun deleteBudget(id: String) = planningAction { it.copy(planning = it.planning.copy(budgets = it.planning.budgets.filterNot { budget -> budget.id == id })) }
    fun copyBudgets(month: String) = planningAction { snapshot ->
        val previousMonth = YearMonth.parse(month).minusMonths(1).toString()
        val existingMajors = snapshot.planning.budgets.filter { it.month == month }.map { it.major }.toSet()
        val source = snapshot.planning.budgets.filter { it.month == previousMonth && it.major !in existingMajors }
        require(source.isNotEmpty()) { "上月沒有可複製的新上限；當月已設定的預算會保留。" }
        source.fold(snapshot) { current, budget -> Planning.saveBudget(current, budget.copy(id = UUID.randomUUID().toString(), month = month)) }
    }
    fun saveGoal(goal: SavingsGoal) = planningAction { Planning.saveGoal(it, goal) }
    fun allocateGoal(id: String, deltaMinor: Long) = planningAction { Planning.allocate(it, id, deltaMinor) }
    fun deleteGoal(id: String) = planningAction { it.copy(planning = it.planning.copy(goals = it.planning.goals.filterNot { goal -> goal.id == id })) }
    fun reconcileAccount(id: String, actualMinor: Long, expectedFingerprint: String) = planningAction {
        Planning.reconcile(it, id, actualMinor, expectedFingerprint)
    }
    fun checkForUpdate() = updateAction {
        _appUpdate.value = AppUpdateUiState(updater.currentVersion, checking = true)
        updateFile = null
        val release = updater.check()
        _appUpdate.value = AppUpdateUiState(updater.currentVersion, release = release,
            message = if (release == null) "目前已是最新版本" else "有新版本可更新")
    }
    fun downloadUpdate() = updateAction {
        val release = requireNotNull(_appUpdate.value.release) { "請先檢查更新" }
        _appUpdate.value = _appUpdate.value.copy(downloading = true, ready = false, progress = 0, message = null)
        updateFile = null
        updateFile = updater.download(release) { progress -> _appUpdate.update { it.copy(progress = progress) } }
        _appUpdate.value = _appUpdate.value.copy(downloading = false, ready = true, progress = 100)
        openUpdateInstaller()
    }
    fun installUpdate() = updateAction { openUpdateInstaller() }
    private suspend fun openUpdateInstaller() {
        val file = requireNotNull(updateFile) { "請重新下載更新" }
        val result = withContext(Dispatchers.Main) { updater.install(file) }
        _appUpdate.value = _appUpdate.value.copy(message = when (result) {
            InstallAction.NEEDS_PERMISSION -> "請允許口袋帳本安裝應用程式，返回後按「安裝更新」"
            InstallAction.OPENED_INSTALLER -> "請在 Android 安裝畫面確認更新；取消後仍可再按「安裝更新」"
        })
    }
    private fun updateAction(block: suspend () -> Unit) {
        viewModelScope.launch {
            operations.withLock {
                _busy.value = true
                try { withContext(Dispatchers.IO) { block() } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    val text = when (error) {
                        is AppUpdateException -> error.message ?: "更新未完成，請重試"
                        is IllegalArgumentException, is IllegalStateException -> error.message ?: "更新未完成，請重試"
                        is java.io.IOException -> "無法連線檢查或下載更新，請確認網路後重試"
                        else -> "更新未完成，請重新檢查更新或 GitHub 連線"
                    }
                    _appUpdate.value = _appUpdate.value.copy(message = text)
                } finally {
                    _appUpdate.value = _appUpdate.value.copy(checking = false, downloading = false)
                    _busy.value = false
                }
            }
        }
    }
    fun connectPCloud(clientId: String, directory: String) = cloudAction("正在開啟 pCloud 授權") {
        val url = backup.startLogin(clientId, directory)
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        withContext(Dispatchers.Main) { getApplication<Application>().startActivity(intent) }
        null
    }
    fun finishCloudLogin(callback: String) = cloudAction("正在確認 pCloud 授權") {
        backup.finishLogin(callback)
        _backupFiles.value = emptyList()
        _backupDetails.value = emptyMap()
        if (backup.dailyEnabled()) "pCloud 已重新連線，每日檢查維持啟用"
        else "pCloud 已連線，請確認備份位置並視需要開啟每日檢查"
    }
    fun disconnectPCloud() = cloudAction("正在解除連線") {
        backup.disconnect()
        _backupFiles.value = emptyList()
        _backupDetails.value = emptyMap()
        "已解除連線，雲端檔案仍保留"
    }
    fun enableDailyBackup() = cloudAction("正在設定每日備份") {
        backup.enableDaily()
        "已啟用每日備份"
    }
    fun disableDailyBackup() = cloudAction("正在停用每日備份") { backup.disableDaily(); "每日備份已停用，仍可讀取及還原 pCloud 備份" }
    fun setBackupTime(hour: Int, minute: Int) = cloudAction("正在儲存排程") {
        backup.setDailyTime(hour, minute)
        "每日時間已設為 %02d:%02d；手動備份不影響排程".format(hour, minute)
    }
    fun testBackup() = cloudAction("正在測試備份") {
        backup.probeBackup()
        "測試檔已寫入、讀回、改名並清除，未上傳帳本"
    }
    fun backupNow() = cloudAction("正在備份到 pCloud") {
        backup.backupNow()
        val success = "帳本 ZIP 和財務分析.xlsx 已備份並驗證"
        try {
            loadVersions()
            success
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            invalidateCloudList()
            "$success。版本清單尚未更新，請重新讀取。"
        }
    }
    fun refreshBackupFiles() = cloudAction("正在讀取雲端版本") { loadVersions() }

    private suspend fun loadVersions(): String? {
        val local = if (safety.exists()) listOf(LOCAL_SAFETY) else emptyList()
        val generation = backup.archiveGeneration()
        val files = if (backup.connected()) backup.listBackupDetails() else emptyList()
        listedGeneration = generation
        _backupDetails.value = files.associateBy { it.name }
        _backupFiles.value = local + files.map { it.name }
        if (generation != backup.archiveGeneration()) {
            invalidateCloudList()
            return "備份已更新，請重新讀取版本"
        }
        return if (files.isEmpty() && backup.connected()) "這個資料夾尚無可還原的 ZIP" else null
    }
    fun refreshLocalSafetyCopy() = action {
        val local = if (safety.exists()) listOf(LOCAL_SAFETY) else emptyList()
        _backupFiles.value = local + _backupFiles.value.filterNot { it == LOCAL_SAFETY }
        if (local.isEmpty()) _message.value = "尚無本機安全副本；匯入或還原帳本前會自動保留。"
    }
    fun previewRemoteBackup(path: String) {
        if (path == LOCAL_SAFETY) return action { preparePreview(safety.read(), true, LOCAL_SAFETY) }
        cloudAction("正在驗證雲端備份") {
            val selected = requireNotNull(_backupDetails.value[path]) { "請重新讀取雲端版本" }
            val data = try { backup.download(path, selected) }
            catch (failure: CloudException) { invalidateCloudList(); throw failure }
            operations.withLock {
                check(_pendingImport.value == null) { "已有其他還原預覽，請先完成或取消" }
                preparePreview(data, true, "pCloud · $path")
            }
            null
        }
    }
    fun readImport(uri: Uri) = action {
        val current = repository.snapshot()
        require(current.transactions.isEmpty() && current.trash.isEmpty() && current.investments.isEmpty()) { "已有交易、投資或垃圾桶紀錄，不能再次首次匯入；請選擇備份還原" }
        val bytes = readBounded(uri)
        try { preparePreview(LedgerJson.format.decodeFromString(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")), false) }
        finally { bytes.fill(0) }
    }
    fun previewLocalBackup(uri: Uri, password: String) = action {
        val chars = password.toCharArray()
        val encrypted = readBounded(uri)
        try {
            val plain = BackupCrypto.decrypt(encrypted, chars)
            try { preparePreview(LedgerJson.format.decodeFromString(plain.toString(Charsets.UTF_8)), true, "舊版加密檔 .mpf") }
            finally { plain.fill(0) }
        } finally { chars.fill('\u0000') }
    }
    private suspend fun preparePreview(data: LedgerSnapshot, restore: Boolean, source: String = "JSON") {
        check(_pendingImport.value == null) { "已有其他還原預覽，請先完成或取消" }
        val errors = Ledger.validate(data)
        require(errors.isEmpty()) { errors.take(5).joinToString("\n") }
        require(LedgerJson.format.encodeToString(data).toByteArray(Charsets.UTF_8).size <= BackupCrypto.MAX_PLAINTEXT_BYTES) { "帳本超過可完整備份的 8 MiB 上限" }
        val incoming = Trash.pruneExpired(data.currentFormat())
        val before = repository.snapshot()
        previewCurrent = before
        candidate = incoming
        val balances = Ledger.balancesAsOf(incoming, java.time.LocalDate.now(java.time.ZoneId.of("Asia/Taipei")))
        val accounts = incoming.accounts.joinToString("\n") { "${it.name}：${TwdDisplay.amount(balances.getValue(it.id))}${if (it.kind == AccountKind.CREDIT) "（未繳）" else ""}" }
        val planning = incoming.planning
        val planningSummary = "${planning.rules.size} 個固定收支 · ${planning.budgets.size} 筆月預算 · ${planning.goals.size} 個目標\n${planning.occurrences.size} 筆週期處理紀錄 · ${planning.reconciliations.size} 筆對帳紀錄"
        val trashSummary = "${incoming.transactions.count { it.splits.isNotEmpty() }} 筆拆分交易 · ${incoming.trash.size} 筆垃圾桶紀錄" +
            if (data.trash.size > incoming.trash.size) "\n另有 ${data.trash.size - incoming.trash.size} 筆垃圾桶紀錄已超過 30 天，不再匯入。" else ""
        val investmentSummary = if (incoming.investments.isEmpty()) "" else "\n${incoming.investments.size} 筆投資紀錄 · ${Investments.portfolio(incoming).positions.size} 檔標的"
        fun summary(accountDetails: String) = "${incoming.transactions.size} 筆交易 · ${incoming.accounts.size} 個帳戶 · ${incoming.categories.size} 個分類\n\n$accountDetails\n\n$planningSummary\n$trashSummary$investmentSummary\n\n確認後${if (restore) "替換目前帳本" else "匯入完整帳本"}；原帳本先保存為本機加密安全副本。"
        _message.value = null
        _pendingImport.value = ImportPreview(summary(accounts), restore, summary("帳戶餘額已隱藏"),
            if (restore) "來源　$source\n" + RestoreComparison.describe(before, incoming) else null)
    }
    fun confirmImport() = action {
        val data = requireNotNull(candidate) { "請先預覽檔案" }
        val preview = requireNotNull(_pendingImport.value)
        repository.replace(data, !preview.isRestore, previewCurrent, safety::save)
        candidate = null; previewCurrent = null; _pendingImport.value = null
        startClosingPrices()
        _message.value = if (preview.isRestore) RESTORED else "匯入完成，筆數、金額、分類與餘額讀回核對通過"
        backup.enqueueCatchUp()
        reminders.enqueueCheck()
    }
    fun cancelImport() { if (!_busy.value) { candidate = null; previewCurrent = null; _pendingImport.value = null } }
    private fun readBounded(uri: Uri): ByteArray {
        return getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count == -1) break
                require(output.size() + count <= 10 * 1024 * 1024) { "檔案超過 10 MiB 上限" }
                output.write(chunk, 0, count)
            }
            output.toByteArray()
        } ?: error("無法讀取檔案")
    }
    companion object {
        const val LOCAL_SAFETY = "本機：上次匯入／還原前的安全副本"
        const val RESTORED = "還原完成，筆數、金額、分類與餘額讀回核對通過"
    }
}
