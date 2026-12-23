@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.ai.AiEntryDraft
import com.qbiexyz.mypocketfinance.ai.AiViewModel
import com.qbiexyz.mypocketfinance.investment.ReferenceFxStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Compare saved values, excluding panel expansion, focus and harmless numeric formatting. */
private fun entryValues(type: TransactionType, amount: String, title: String, date: String?, from: String?, to: String?, category: String?, note: String, split: Boolean, parts: List<SplitDraft>, favorite: Boolean): List<String> {
    return listOf(type.name, canonicalAmount(amount), title.trim(), date.orEmpty(), from.orEmpty(), to.orEmpty(), category.orEmpty(), note.trim(), split.toString(), favorite.toString()) +
        if (split) parts.flatMap { listOf(it.id, canonicalAmount(it.amount), it.categoryId.orEmpty(), it.title.trim()) } else emptyList()
}

private data class ExpenseForm(
    val amount: String, val title: String, val date: String, val from: String?, val category: String?,
    val note: String, val expandedNote: Boolean, val split: Boolean, val parts: List<SplitDraft>,
    val favorite: Boolean, val requireAccount: Boolean, val categoryFromName: Boolean,
    val foreign: ForeignCardCharge?, val requestRate: Boolean, val accountChosen: Boolean, val amountEntered: Boolean
) : java.io.Serializable

@Composable
internal fun TransactionEditor(
    snapshot: LedgerSnapshot, original: Transaction?, favorite: Favorite?, favoriteOnly: Boolean,
    autoKeyboard: Boolean, busy: Boolean, feedback: String?, onClose: () -> Unit,
    onSave: (Transaction, Boolean) -> Unit, onSaveFavorite: (Favorite) -> Unit, onDelete: () -> Unit,
    seed: Transaction? = null, onDuplicate: ((Transaction) -> Unit)? = null, onRefund: ((Transaction) -> Unit)? = null,
    accountShortcut: Account? = null, ai: AiViewModel? = null, billingMonth: String? = null,
    onSaveAndContinue: ((Transaction, Boolean) -> Unit)? = null,
    onCreateCategory: ((Category) -> Unit)? = null, onCreateAccount: ((Account) -> Unit)? = null
) {
    val initial = original ?: seed
    if (initial?.type == TransactionType.REFUND) {
        RefundEditor(snapshot, initial, original != null, busy, feedback, onClose, { onSave(it, false) }, onDelete)
        return
    }
    val initialType = initial?.type ?: favorite?.type ?: accountShortcut?.let { if (it.kind == AccountKind.CREDIT) TransactionType.REPAYMENT else TransactionType.TRANSFER } ?: TransactionType.EXPENSE
    val initialDate = rememberSaveable { initial?.date ?: today().toString() }
    val initialAmount = (initial?.amountMinor ?: favorite?.amountMinor)?.let(Ledger::formatAmount).orEmpty()
    val initialTitle = initial?.title ?: favorite?.title ?: accountShortcut?.let { typeLabel(initialType) }.orEmpty()
    val initialNote = initial?.note ?: favorite?.note.orEmpty()
    val originalCategories = initial?.let { tx -> tx.splits.map { it.categoryId }.toSet() + listOfNotNull(tx.categoryId) }.orEmpty()
    val availableCategories = snapshot.categories.filter { !it.archived || it.id in originalCategories }
    val initialCategory = (initial?.categoryId ?: favorite?.categoryId)?.takeIf { id -> availableCategories.any { it.id == id } }
    val availableAccounts = LedgerInsights.preferredAccounts(snapshot.accounts.filter { !it.archived || (initial != null && (it.id == initial.fromAccountId || it.id == initial.toAccountId)) })
    val defaultId = rememberExpenseAccount(snapshot)
    val expenseDefault = availableAccounts.firstOrNull { !it.archived && it.id == defaultId }
        ?: LedgerInsights.defaultExpenseAccount(availableAccounts)
    fun fromOptionsFor(kind: TransactionType) = availableAccounts.filter { kind == TransactionType.EXPENSE || it.kind != AccountKind.CREDIT }
    fun toOptionsFor(kind: TransactionType, from: String?) = availableAccounts.filter { it.id != from && if (kind == TransactionType.REPAYMENT) it.kind == AccountKind.CREDIT else it.kind != AccountKind.CREDIT }
    val initialFromOptions = fromOptionsFor(initialType)
    val initialFrom = if (accountShortcut != null) accountShortcut.id.takeIf { accountShortcut.kind != AccountKind.CREDIT } else if (initialType == TransactionType.INCOME) null else
        (initial?.fromAccountId ?: favorite?.fromAccountId)?.takeIf { id -> initialFromOptions.any { it.id == id } }
            ?: if (favorite != null) null else if (initialType == TransactionType.EXPENSE) expenseDefault?.id else initialFromOptions.firstOrNull()?.id
    val initialToOptions = toOptionsFor(initialType, initialFrom)
    val initialTo = if (accountShortcut != null) accountShortcut.id.takeIf { accountShortcut.kind == AccountKind.CREDIT } else if (initialType == TransactionType.EXPENSE) null else
        (initial?.toAccountId ?: favorite?.toAccountId)?.takeIf { id -> initialToOptions.any { it.id == id } } ?: if (favorite != null) null else initialToOptions.firstOrNull()?.id
    val initialParts = initial?.splits.orEmpty().map { SplitDraft.from(it, snapshot.categories) }
    val itemId = rememberSaveable { initial?.id ?: if (favoriteOnly) favorite?.id ?: UUID.randomUUID().toString() else UUID.randomUUID().toString() }
    var type by rememberSaveable { mutableStateOf(initialType) }
    var amount by rememberSaveable { mutableStateOf(initialAmount) }
    var amountEntered by rememberSaveable { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf(initialTitle) }
    var foreign by rememberSaveable { mutableStateOf(initial?.foreignCard) }
    var requestRate by rememberSaveable { mutableStateOf(false) }
    var fxDialog by rememberSaveable { mutableStateOf(false) }
    var date by rememberSaveable { mutableStateOf(initialDate) }
    var fromId by rememberSaveable { mutableStateOf(initialFrom) }
    var toId by rememberSaveable { mutableStateOf(initialTo) }
    var categoryId by rememberSaveable { mutableStateOf(initialCategory) }
    var note by rememberSaveable { mutableStateOf(initialNote) }
    var noteExpanded by rememberSaveable { mutableStateOf(initialNote.isNotEmpty()) }
    var moreOpen by remember { mutableStateOf(false) }
    var favoritesOpen by rememberSaveable { mutableStateOf(false) }
    var aiOpen by rememberSaveable { mutableStateOf(false) }
    var pendingAiDraft by rememberSaveable { mutableStateOf<AiEntryDraft?>(null) }
    var pendingFavoriteId by rememberSaveable { mutableStateOf<String?>(null) }
    // A template with unavailable accounts must request an explicit choice, not charge a default account.
    var requireAccountChoice by rememberSaveable { mutableStateOf(favorite != null) }
    var initialFocusHandled by rememberSaveable { mutableStateOf(false) }
    var focusNote by remember { mutableStateOf(false) }
    var makeFavorite by rememberSaveable { mutableStateOf(false) }
    var splitMode by rememberSaveable { mutableStateOf(initialParts.isNotEmpty()) }
    var splitDrafts by rememberSaveable(stateSaver = SplitDraftSaver) { mutableStateOf(initialParts) }
    var leaveSplitConfirm by rememberSaveable { mutableStateOf(false) }
    var leaveConfirm by rememberSaveable { mutableStateOf(false) }
    var calculatorOpen by rememberSaveable { mutableStateOf(false) }
    var dateOpen by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorField by remember { mutableStateOf<Int?>(null) }
    var errorPartId by remember { mutableStateOf<String?>(null) }
    var duplicatePending by remember { mutableStateOf<Transaction?>(null) }
    var duplicateContinue by remember { mutableStateOf(false) }
    var previewDuplicates by remember { mutableStateOf(false) }
    var validationAttempt by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val titleFocus = remember { FocusRequester() }
    val noteFocus = remember { FocusRequester() }
    val recentCategories = remember(snapshot.transactions, snapshot.categories, title) { RecentCategories.forEntry(snapshot, title) }
    val quickEntry = !favoriteOnly && original == null && accountShortcut == null
    val shortcuts = quickEntry && type == TransactionType.EXPENSE && !splitMode
    val format = moneyFormatter()
    val scope = rememberCoroutineScope()
    val anchors = remember { List(6) { BringIntoViewRequester() } }
    val fromOptions = fromOptionsFor(type)
    val toOptions = toOptionsFor(type, fromId)
    val initialValues = entryValues(initialType, initialAmount, initialTitle, initialDate.takeUnless { favoriteOnly }, initialFrom, initialTo, initialCategory, initialNote, initialParts.isNotEmpty(), initialParts, false)
    val currentValues = entryValues(type, amount, title, date.takeUnless { favoriteOnly }, fromId, toId, categoryId.takeIf { type == TransactionType.EXPENSE && !splitMode }, note, splitMode, splitDrafts, makeFavorite)
    val dirty = seed != null || initialValues != currentValues || foreign != initial?.foreignCard
    val context = LocalContext.current
    val rateStore = remember(context) { ReferenceFxStore(context.applicationContext) }
    val billing = snapshot.planning.cardSetup
    val creditCards = availableAccounts.filter { it.kind == AccountKind.CREDIT }
    val preferredCard = creditCards.firstOrNull { it.id == billing?.cardId } ?: LedgerInsights.defaultExpenseAccount(creditCards)
    fun startForeign(input: ForeignCardCharge) {
        val selected = creditCards.firstOrNull { it.id == fromId }
        val card = selected ?: preferredCard?.takeUnless { requireAccountChoice && fromId == null }
        val fee = foreign?.feeBps ?: billing?.takeIf { it.cardId == card?.id }?.foreignFeeBps ?: input.feeBps
        foreign = input.copy(feeBps = fee, statementMonth = foreign?.statementMonth ?: input.statementMonth)
        fromId = card?.id
        amount = ""
        amountEntered = false
        requestRate = true
    }
    val rules = remember(context) { context.getSharedPreferences("entry_title_categories", android.content.Context.MODE_PRIVATE) }
    fun ruleKey(name: String) = name.trim().lowercase(java.util.Locale.ROOT)
    var ruleRevision by remember { mutableIntStateOf(0) }
    fun rememberedCategory(name: String): String? {
        val id = rules.getString(ruleKey(name), null)
        return snapshot.categories.firstOrNull { !it.archived && it.id == id }?.id
    }
    val mapped = remember(title, ruleRevision, snapshot.categories) { rememberedCategory(title) }
    var categoryFromName by rememberSaveable { mutableStateOf(false) }
    val accountRules = remember(context) { context.getSharedPreferences("entry_title_accounts", android.content.Context.MODE_PRIVATE) }
    var accountChosen by rememberSaveable { mutableStateOf(false) }
    var creatingCategoryFor by rememberSaveable { mutableStateOf<String?>(null) }
    var creatingToAccount by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var pendingCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    fun mappedAccount(name: String): String? = accountRules.getString(ruleKey(name), null)
        ?.takeIf { id -> snapshot.accounts.any { it.id == id && !it.archived } }
    fun accountForName(name: String, fallback: String?): String? =
        if (accountRules.contains(ruleKey(name))) mappedAccount(name) else fallback
    fun selectPayment(id: String) {
        accountChosen = true
        fromId = id
    }
    fun updateTitle(value: String) {
        title = value
        if (type == TransactionType.EXPENSE && !splitMode && !favoriteOnly && initial == null && favorite == null) {
            val match = rememberedCategory(value)
            if (categoryFromName || categoryId == null) {
                categoryId = match
                categoryFromName = match != null
            }
            // A deliberate account selection, template, AI proposal or foreign card always wins.
            if (!accountChosen && !requireAccountChoice && foreign == null && accountShortcut == null) {
                fromId = accountForName(value, expenseDefault?.id)
            }
        }
    }
    fun selectCategory(item: Category) {
        if (title.isBlank() && !favoriteOnly) updateTitle(item.minor)
        categoryId = item.id
        categoryFromName = false
    }
    LaunchedEffect(pendingCategoryId, snapshot.categories) {
        val category = snapshot.categories.firstOrNull { it.id == pendingCategoryId && !it.archived } ?: return@LaunchedEffect
        val partId = creatingCategoryFor ?: return@LaunchedEffect
        if (partId.isEmpty()) selectCategory(category)
        else splitDrafts = splitDrafts.map { part ->
            if (part.id == partId) part.copy(categoryId = category.id, major = category.major) else part
        }
        pendingCategoryId = null; creatingCategoryFor = null
    }
    LaunchedEffect(pendingAccountId, snapshot.accounts) {
        val account = snapshot.accounts.firstOrNull { it.id == pendingAccountId && !it.archived } ?: return@LaunchedEffect
        if (creatingToAccount == true) toId = account.id else selectPayment(account.id)
        pendingAccountId = null; creatingToAccount = null
    }
    var undoBefore by rememberSaveable { mutableStateOf<ExpenseForm?>(null) }
    var undoAfter by rememberSaveable { mutableStateOf<ExpenseForm?>(null) }
    var aiDefaults by rememberSaveable { mutableStateOf("") }
    fun expenseForm() = ExpenseForm(amount, title, date, fromId, categoryId, note, noteExpanded, splitMode,
        splitDrafts, makeFavorite, requireAccountChoice, categoryFromName, foreign, requestRate, accountChosen, amountEntered)
    fun undoFill() {
        val previous = undoBefore ?: return
        amount = previous.amount; title = previous.title; date = previous.date; fromId = previous.from
        categoryId = previous.category; categoryFromName = previous.categoryFromName; note = previous.note
        noteExpanded = previous.expandedNote; splitMode = previous.split; splitDrafts = previous.parts
        makeFavorite = previous.favorite; requireAccountChoice = previous.requireAccount
        foreign = previous.foreign; requestRate = previous.requestRate
        accountChosen = previous.accountChosen
        amountEntered = previous.amountEntered
        undoBefore = null; undoAfter = null; aiDefaults = ""
    }
    LaunchedEffect(requestRate, foreign?.currency, foreign?.originalMinor, date) {
        val charge = foreign ?: return@LaunchedEffect
        if (!requestRate) return@LaunchedEffect
        val observation = rateStore.rate(charge.currency, LocalDate.parse(date))
        if (foreign == charge && requestRate) {
            val wasUndoable = undoAfter != null && undoAfter == expenseForm()
            val priced = observation?.let { charge.copy(referenceRate = it.rate, rateDate = it.date.toString()) }
            val estimate = priced?.estimateMinor()
            if (estimate != null && amount.isBlank()) {
                foreign = priced
                amount = Ledger.formatAmount(estimate)
            }
            requestRate = false
            if (wasUndoable) undoAfter = expenseForm()
        }
    }
    val requestClose = { if (!busy) { if (dirty) leaveConfirm = true else onClose() } }

    LaunchedEffect(type, snapshot.accounts) {
        // Restored forms can render before Room emits its first snapshot.
        if (snapshot.accounts.isEmpty()) return@LaunchedEffect
        if (type == TransactionType.INCOME) fromId = null
        else if (fromOptions.none { it.id == fromId }) fromId = when {
            accountShortcut != null || requireAccountChoice -> null
            type != TransactionType.EXPENSE -> fromOptions.firstOrNull()?.id
            shortcuts && initial == null && foreign == null -> accountForName(title, expenseDefault?.id)
            else -> expenseDefault?.id
        }
        if (type == TransactionType.EXPENSE) toId = null
        else if (toOptionsFor(type, fromId).none { it.id == toId }) toId = if (accountShortcut != null || requireAccountChoice) null else toOptionsFor(type, fromId).firstOrNull()?.id
        if (type != TransactionType.EXPENSE) categoryId = null
    }
    LaunchedEffect(fromId) { if (type != TransactionType.EXPENSE && toId == fromId) toId = if (accountShortcut != null || requireAccountChoice) null else toOptions.firstOrNull()?.id }
    LaunchedEffect(availableCategories) {
        if (snapshot.categories.isNotEmpty() && availableCategories.none { it.id == categoryId }) categoryId = null
    }

    fun keepEnteredAmount(item: Favorite): Boolean = quickEntry && initial == null && !splitMode && foreign == null &&
        type == item.type && (type == TransactionType.EXPENSE || type == TransactionType.INCOME) &&
        amountEntered && amount.isNotBlank()

    fun applyFavorite(item: Favorite) {
        if (busy) return
        if (!keepEnteredAmount(item)) {
            amount = item.amountMinor?.let(Ledger::formatAmount).orEmpty()
            amountEntered = false
        }
        foreign = null; requestRate = false
        requireAccountChoice = true
        categoryFromName = false
        undoAfter = null; undoBefore = null
        type = item.type
        title = item.title
        note = item.note
        noteExpanded = item.note.isNotBlank()
        focusNote = false
        fromId = item.fromAccountId.takeUnless { item.type == TransactionType.INCOME }?.takeIf { id ->
            fromOptionsFor(item.type).any { it.id == id && !it.archived }
        }
        toId = item.toAccountId.takeUnless { item.type == TransactionType.EXPENSE }?.takeIf { id ->
            toOptionsFor(item.type, fromId).any { it.id == id && !it.archived }
        }
        categoryId = item.categoryId.takeIf { item.type == TransactionType.EXPENSE }?.takeIf { id ->
            snapshot.categories.any { it.id == id && !it.archived }
        }
        splitMode = false
        splitDrafts = emptyList()
        makeFavorite = false
        error = null
        errorField = null
        errorPartId = null
        initialFocusHandled = true
        pendingFavoriteId = null
        favoritesOpen = false
    }

    fun applyAiDraft(draft: AiEntryDraft) {
        if (busy) return
        undoBefore = expenseForm()
        // Leave unresolved or newly archived accounts blank; never silently substitute a default.
        requireAccountChoice = true
        type = TransactionType.EXPENSE
        amount = draft.amountMinor?.let(Ledger::formatAmount).orEmpty()
        amountEntered = false
        foreign = null; requestRate = false
        title = draft.title
        date = draft.date
        fromId = draft.accountId?.takeIf { id -> snapshot.accounts.any { it.id == id && !it.archived } }
        draft.foreignCard?.let(::startForeign)
        toId = null
        categoryFromName = rememberedCategory(draft.title) != null
        categoryId = rememberedCategory(draft.title) ?: draft.categoryId?.takeIf { id -> snapshot.categories.any { it.id == id && !it.archived } }
        note = ""; noteExpanded = false; focusNote = false
        splitMode = false; splitDrafts = emptyList(); makeFavorite = false
        error = null; errorField = null; errorPartId = null
        initialFocusHandled = true
        undoAfter = expenseForm()
        aiDefaults = listOfNotNull("預設今天".takeIf { draft.defaultDate }, "預設付款帳戶".takeIf { draft.defaultAccount && fromId != null }).joinToString("、")
        pendingAiDraft = null; aiOpen = false
    }

    fun checkedAmount(): Long? {
        val minor = if (favoriteOnly && amount.isBlank()) null else Ledger.parseAmount(amount)
        require(minor == null || minor > 0) { "金額必須大於 0。" }
        return minor
    }
    fun checkField(field: Int, partId: String? = null) {
        when (field) {
            0 -> checkedAmount()
            1 -> require(title.isNotBlank()) { "請輸入項目名稱。" }
            2 -> if (type == TransactionType.EXPENSE) {
                if (splitMode) {
                    if (partId == null) validatedSplits(splitDrafts, requireNotNull(checkedAmount()))
                    else splitDrafts.indexOfFirst { it.id == partId }.takeIf { it >= 0 }?.let { validatedSplit(splitDrafts[it], it) }
                } else if (!favoriteOnly) require(categoryId != null) { "請選擇分類，也可在此新增。" }
            }
            3 -> if (!favoriteOnly) {
                if (type != TransactionType.INCOME) require(fromId != null) { "請選擇付款帳戶，也可在此新增。" }
                if (type != TransactionType.EXPENSE) require(toId != null) {
                    if (type == TransactionType.REPAYMENT) { if (toOptions.isEmpty()) "請先建立信用卡帳戶。" else "請選擇還款信用卡。" } else "請選擇收款帳戶。"
                }
            }
            5 -> require(runCatching { LocalDate.parse(date).year in 1..9999 }.getOrDefault(false)) { "請選擇有效日期。" }
        }
    }
    LaunchedEffect(errorField, errorPartId, type, amount, title, categoryId, fromId, toId, date, splitMode, splitDrafts) {
        errorField?.let { field ->
            if (runCatching { checkField(field, errorPartId) }.isSuccess) { error = null; errorField = null; errorPartId = null }
        }
    }

    fun save(duplicate: Boolean = false, allowDuplicate: Boolean = false, continueEntry: Boolean = false) {
        if (busy) return
        error = null
        errorField = null
        errorPartId = null
        var field = 0
        try {
            val minor = checkedAmount()
            field = 1
            checkField(1)
            val cleanFrom = if (type == TransactionType.INCOME) null else fromId
            val cleanTo = if (type == TransactionType.EXPENSE) null else toId
            val cleanCategory = if (type == TransactionType.EXPENSE && !splitMode) categoryId else null
            field = 2
            checkField(2)
            val parts = if (splitMode) validatedSplits(splitDrafts, requireNotNull(minor)) else emptyList()
            field = 3
            checkField(3)
            if (favoriteOnly) {
                val item = Favorite(itemId, title.trim(), type, minor, cleanFrom, cleanTo, cleanCategory, note.trim())
                field = -1
                val errors = Ledger.validate(snapshot.copy(favorites = snapshot.favorites.filterNot { it.id == item.id } + item))
                require(errors.isEmpty()) { errors.firstOrNull().orEmpty() }
                onSaveFavorite(item)
            } else {
                field = 5
                checkField(5)
                val tx = Transaction(itemId, date, type, title.trim(), requireNotNull(minor), cleanFrom, cleanTo, cleanCategory, note.trim(), createdAt = original?.createdAt ?: Instant.now().toString(), updatedAt = Instant.now().toString(), source = original?.source ?: emptyMap(), splits = parts, foreignCard = foreign)
                field = -1
                val errors = Ledger.validate(snapshot.copy(transactions = snapshot.transactions.filterNot { it.id == itemId } + tx))
                require(errors.isEmpty()) { errors.firstOrNull().orEmpty() }
                if (!duplicate && original == null && !allowDuplicate && DuplicateTransactions.matches(snapshot, tx).isNotEmpty()) {
                    duplicateContinue = continueEntry
                    duplicatePending = tx
                    return
                }
                when {
                    duplicate -> onDuplicate?.invoke(tx)
                    continueEntry && onSaveAndContinue != null -> onSaveAndContinue(tx, makeFavorite && !splitMode)
                    else -> onSave(tx, makeFavorite && !splitMode)
                }
            }
        } catch (e: IllegalArgumentException) {
            error = e.message ?: "請檢查輸入內容。"
            errorField = field.takeIf { it >= 0 }
            errorPartId = (e as? SplitInputException)?.partId
            validationAttempt++
            if (errorPartId == null && field >= 0) scope.launch { delay(150); anchors[field].bringIntoView() }
        }
    }

    EditorSheet(
        if (favoriteOnly) { if (favorite == null) "新增常用項目" else "編輯常用項目" } else if (seed != null) "複製一筆" else if (accountShortcut != null) typeLabel(type) else if (original == null) "記一筆" else "編輯交易",
        requestClose, closeEnabled = !busy,
        actions = {
            if (!favoriteOnly && original == null) {
                val dismissInput = inputDismissAction()
                if (ai != null && type == TransactionType.EXPENSE) IconButton(
                    onClick = { dismissInput(); initialFocusHandled = true; ai.reset(); aiOpen = true },
                    enabled = !busy, modifier = Modifier.testTag("entry-ai")
                ) { Icon(Icons.Default.AutoAwesome, "一句話記帳") }
                Box {
                    IconButton(onClick = { dismissInput(); moreOpen = true }, enabled = !busy, modifier = Modifier.testTag("entry-more")) {
                        Icon(if (makeFavorite) Icons.Default.BookmarkAdded else Icons.Default.MoreVert, "更多")
                    }
                    DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                        if (type == TransactionType.EXPENSE && creditCards.isNotEmpty()) DropdownMenuItem(
                            text = { Text("外幣刷卡") }, onClick = { dismissInput(); moreOpen = false; fxDialog = true })
                        DropdownMenuItem(text = { Text("套用常用項目") }, enabled = !busy,
                            leadingIcon = { Icon(Icons.Default.Bookmarks, null) },
                            onClick = { dismissInput(); moreOpen = false; favoritesOpen = true }, modifier = Modifier.testTag("entry-apply-favorite"))
                        DropdownMenuItem(text = { Text("同時存為常用項目") }, enabled = !busy && !splitMode,
                            trailingIcon = { if (makeFavorite) Icon(Icons.Default.Check, "已勾選") },
                            onClick = { makeFavorite = !makeFavorite; moreOpen = false }, modifier = Modifier.testTag("entry-save-favorite"))
                    }
                }
            }
        },
        footer = {
            val dismissInput = inputDismissAction()
            Surface(color = Panel, shadowElevation = 8.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (undoAfter != null && type == TransactionType.EXPENSE && undoAfter == expenseForm()) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(if (aiDefaults.isEmpty()) "已填入 AI 草稿" else "已填入 · $aiDefaults", Modifier.weight(1f), color = Muted)
                            TextButton(onClick = ::undoFill, enabled = !busy, modifier = Modifier.testTag("undo-ai-entry")) { Text("撤回") }
                        }
                    }
                    if (errorField == null) FieldErrorText(error, "transaction-form-error")
                    feedback?.let { Text(it, color = Coral, style = MaterialTheme.typography.bodySmall) }
                    EntryActions(busy, favoriteOnly, quickEntry && onSaveAndContinue != null) { again ->
                        dismissInput()
                        save(continueEntry = again)
                    }
                }
            }
        }
    ) {
        val dismissInput = inputDismissAction()
        val keyboard = LocalSoftwareKeyboardController.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        LaunchedEffect(autoKeyboard, busy, windowFocused, lifecycleState, initialFocusHandled) {
            // A widget can create the editor before initial loading and window focus are ready.
            if (autoKeyboard && !aiOpen && !favoriteOnly && initial == null && !busy && windowFocused &&
                lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && !initialFocusHandled) {
                withFrameNanos { }
                focus.requestFocus()
                withFrameNanos { }
                keyboard?.show()
                initialFocusHandled = true
            }
        }
        OutlinedTextField(
            amount, { requestRate = false; amount = it; amountEntered = true },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).bringIntoViewRequester(anchors[0]).testTag("entry-amount"),
            label = { Text(if (favoriteOnly) "金額（可留空）" else if (foreign != null) "含費台幣總額" else "金額") },
            prefix = { Text("NT$ ") },
            trailingIcon = {
                IconButton(onClick = { dismissInput(); calculatorOpen = true }, enabled = !busy,
                    modifier = Modifier.testTag("entry-calculator")) { Icon(Icons.Default.Calculate, "金額計算機") }
            },
            textStyle = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { titleFocus.requestFocus() }), enabled = !busy,
            supportingText = if (favoriteOnly) { { Text("留空時，每次記帳再輸入金額。") } } else null
        )
        FieldErrorText(error.takeIf { errorField == 0 }, "transaction-form-error")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TransactionType.entries.filterNot { it == TransactionType.REFUND }.forEach { option ->
                FilterChip(selected = type == option, onClick = {
                    dismissInput()
                    if (type != option) {
                        foreign = null; requestRate = false; categoryFromName = false; accountChosen = false
                        amountEntered = false
                        requireAccountChoice = false; type = option; fromId = null; toId = null; categoryId = null
                        error = null; errorField = null
                    }
                }, label = { Text(typeLabel(option)) }, enabled = !busy && (!splitMode || option == TransactionType.EXPENSE))
            }
        }
        val quickExpense = remember(title, amount, type, splitMode, favoriteOnly, initial, favorite) {
            if (type == TransactionType.EXPENSE && amount.isBlank() && !splitMode && !favoriteOnly && initial == null && favorite == null)
                QuickExpense.parse(title) else null
        }
        val foreignInput = if (type == TransactionType.EXPENSE && amount.isBlank() && !favoriteOnly && initial == null &&
            !splitMode && creditCards.isNotEmpty()) ForeignExpenseInput.parse(title) else null
        fun fillQuickExpense() {
            foreignInput?.let { value -> startForeign(value.charge); updateTitle(value.name) }
            quickExpense?.let { value ->
                amount = Ledger.formatAmount(value.amountMinor)
                amountEntered = true
                updateTitle(value.title)
            }
            dismissInput()
        }
        OutlinedTextField(title, ::updateTitle, Modifier.fillMaxWidth().focusRequester(titleFocus).bringIntoViewRequester(anchors[1]).testTag("entry-title"), label = { Text("項目名稱") }, placeholder = { Text(if (type == TransactionType.EXPENSE && amount.isBlank()) "例如：午餐 120" else "例如：午餐") }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { fillQuickExpense() }), enabled = !busy)
        if (quickExpense != null) AssistChip(onClick = ::fillQuickExpense, enabled = !busy, label = { Text("填入 ${quickExpense.title} · NT$ ${money(quickExpense.amountMinor)}") }, modifier = Modifier.testTag("quick-expense-fill"))
        if (foreignInput != null) AssistChip(onClick = ::fillQuickExpense, enabled = !busy,
            label = { Text("填入 ${foreignInput.charge.currency} ${foreignInput.charge.originalText()}") }, modifier = Modifier.testTag("quick-foreign-fill"))
        foreign?.let { charge ->
            ForeignChargeDetails(charge, amount, date, requestRate, !busy, onChange = { requestRate = false; foreign = it },
                onEditOriginal = { dismissInput(); fxDialog = true }, onRequestRate = { amount = ""; requestRate = true }, billingMonth = billingMonth)
        }
        FieldErrorText(error.takeIf { errorField == 1 }, "transaction-form-error")
        QuickNamesRow(snapshot.quickNames, !busy) { name -> updateTitle(name); dismissInput() }
        if (type == TransactionType.EXPENSE) Column(Modifier.fillMaxWidth().testTag("entry-category"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (shortcuts && !splitMode) CategoryShortcuts(recentCategories, categoryId, !busy) {
                dismissInput()
                selectCategory(it)
            }
            if (!favoriteOnly) {
                FilterChip(splitMode, {
                    dismissInput()
                    if (!splitMode) { splitDrafts = listOf(SplitDraft(categoryId = categoryId, major = availableCategories.find { it.id == categoryId }?.major), SplitDraft()); splitMode = true; makeFavorite = false; error = null }
                    else leaveSplitConfirm = true
                }, label = { Text(if (splitMode) "改回單一分類" else "拆分分類") }, enabled = !busy, modifier = Modifier.testTag("split-category"))
            }
            if (splitMode) {
                Text("整筆只扣款一次；拆分合計需等於總金額。", color = Muted, style = MaterialTheme.typography.bodySmall)
                SplitEditor(splitDrafts, amount, availableCategories, busy, { splitDrafts = it }, errorPartId, validationAttempt, anchors[2], recentCategories, error.takeIf { errorField == 2 },
                    onCreateCategory = if (onCreateCategory != null) ({ creatingCategoryFor = it }) else null)
            } else Box(Modifier.bringIntoViewRequester(anchors[2])) {
                Column {
                    CategoryField("分類", categoryId, availableCategories, !busy, recentCategories,
                        onCreate = if (onCreateCategory != null) ({ creatingCategoryFor = "" }) else null, onSelect = ::selectCategory)
                    if (!favoriteOnly && original == null && title.isNotBlank() && categoryId != null) {
                        val checked = mapped == categoryId
                        FilterChip(checked, {
                            val edit = rules.edit()
                            if (checked) edit.remove(ruleKey(title)) else edit.putString(ruleKey(title), categoryId)
                            edit.apply()
                            ruleRevision++
                        }, label = { Text("下次自動帶入此分類") }, enabled = !busy, modifier = Modifier.testTag("remember-title-category"))
                    }
                    FieldErrorText(error.takeIf { errorField == 2 }, "transaction-form-error")
                }
            }
        }
        Column(Modifier.fillMaxWidth().bringIntoViewRequester(anchors[3]).testTag("entry-accounts"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shortcuts && foreign == null) RecentPaymentAccounts(snapshot, fromId, !busy) {
                dismissInput()
                selectPayment(it.id)
            }
            if (type != TransactionType.INCOME) AccountField("付款帳戶", fromOptions.find { it.id == fromId }, if (foreign != null) creditCards else fromOptions, !busy,
                onCreate = if (onCreateAccount != null) ({ creatingToAccount = false }) else null) { selectPayment(it.id) }
            if (type != TransactionType.EXPENSE) AccountField(if (type == TransactionType.REPAYMENT) "還款信用卡" else "收款帳戶", toOptions.find { it.id == toId }, toOptions, !busy,
                onCreate = if (onCreateAccount != null) ({ creatingToAccount = true }) else null) { toId = it.id }
            if (shortcuts && title.isNotBlank() && foreign == null && snapshot.accounts.any { it.id == fromId && !it.archived }) {
                val checked = remember(title, fromId, ruleRevision, snapshot.accounts) { mappedAccount(title) == fromId }
                FilterChip(checked, {
                    val edit = accountRules.edit()
                    if (checked) edit.remove(ruleKey(title)) else edit.putString(ruleKey(title), fromId)
                    edit.apply()
                    ruleRevision++
                }, label = { Text("下次自動帶入此付款帳戶") }, enabled = !busy, modifier = Modifier.testTag("remember-title-account"))
            }
        }
        FieldErrorText(error.takeIf { errorField == 3 }, "transaction-form-error")
        if (type == TransactionType.REPAYMENT) Text("還款只減少付款帳戶餘額與卡債，不重複計入支出。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (type == TransactionType.TRANSFER) Text("轉帳只在現金與銀行帳戶間移動金額，不計入收支。", color = Muted, style = MaterialTheme.typography.bodySmall)
        Column(Modifier.fillMaxWidth().bringIntoViewRequester(anchors[4]).testTag("entry-note-section")) {
            if (noteExpanded) {
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth().focusRequester(noteFocus).testTag("entry-note"), label = { Text("備註（選填）") }, minLines = 1, maxLines = 4, enabled = !busy)
                LaunchedEffect(Unit) { if (focusNote) { noteFocus.requestFocus(); keyboard?.show(); focusNote = false } }
            } else TextButton(onClick = { dismissInput(); focusNote = true; noteExpanded = true }, enabled = !busy, modifier = Modifier.testTag("entry-add-note")) {
                Icon(Icons.Default.Add, null); Spacer(Modifier.width(4.dp)); Text("備註")
            }
        }
        if (!favoriteOnly) Column(Modifier.fillMaxWidth().bringIntoViewRequester(anchors[5]).testTag("entry-date")) {
            AdaptivePair(first = { Text(date, it, style = MaterialTheme.typography.bodyMedium) }, second = { slot ->
                FlowRow(slot, horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { dismissInput(); date = today().toString() }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("今天") }
                TextButton(onClick = { dismissInput(); date = today().minusDays(1).toString() }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("昨天") }
                TextButton(onClick = { dismissInput(); dateOpen = true }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.semantics { contentDescription = "選擇日期" }) { Text("選日期") }
                }
            })
        }
        FieldErrorText(error.takeIf { errorField == 5 }, "transaction-form-error")
        if (original?.type == TransactionType.EXPENSE && onRefund != null) {
            val refunds = Refunds.linked(snapshot, original.id)
            if (refunds.isNotEmpty()) ExpandableDetails("退款紀錄 · ${refunds.size} 筆", "entry-refunds") {
                refunds.forEach { Text("${it.date} · ${snapshot.accounts.find { a -> a.id == it.toAccountId }?.name.orEmpty()} · ${moneyFormatter()(it.amountMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall) }
            }
            val remaining = Refunds.remaining(snapshot, original).sumOf { it.amountMinor }
            OutlinedButton(onClick = { dismissInput(); if (dirty) { errorField = null; error = "請先儲存變更，再新增退款。" } else onRefund(original) }, enabled = !busy && remaining > 0,
                modifier = Modifier.fillMaxWidth().testTag("add-refund")) { Text(if (remaining > 0) "新增退款" else "已全額退款") }
        }
        if (original != null && onDuplicate != null) OutlinedButton(onClick = { dismissInput(); save(duplicate = true) }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("duplicate-transaction")) {
            Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("複製一筆")
        }
        if (original != null) TextButton(onClick = { dismissInput(); onDelete() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.DeleteOutline, null, tint = Coral); Spacer(Modifier.width(8.dp)); Text("刪除交易", color = Coral) }
    }
    if (creatingCategoryFor != null && onCreateCategory != null) {
        CategoryEditorDialog(snapshot, busy, feedback, { creatingCategoryFor = null; pendingCategoryId = null }) { item ->
            pendingCategoryId = item.id
            onCreateCategory(item)
        }
    }
    creatingToAccount?.let { to ->
        val kinds = when {
            (to && type == TransactionType.REPAYMENT) || foreign != null -> listOf(AccountKind.CREDIT)
            type == TransactionType.EXPENSE -> AccountKind.entries
            else -> listOf(AccountKind.BANK, AccountKind.CASH)
        }
        if (onCreateAccount != null) AccountEditor(snapshot, null, busy, feedback,
            { creatingToAccount = null; pendingAccountId = null }, kinds) { item ->
            pendingAccountId = item.id
            onCreateAccount(item)
        }
    }
    if (fxDialog) ForeignAmountDialog(foreign, { fxDialog = false }) {
        fxDialog = false
        startForeign(it)
    }
    if (aiOpen && ai != null) AiEntryFlow(snapshot, ai, { aiOpen = false; pendingAiDraft = null }) { input ->
        if (!busy) {
            val draft = if (input.defaultAccount && input.foreignCard == null) {
                input.copy(accountId = accountForName(input.title, input.accountId))
            } else input
            aiOpen = false
            if (dirty || amount.isNotBlank() || title.isNotBlank() || note.isNotBlank() || categoryId != null || splitMode) pendingAiDraft = draft
            else applyAiDraft(draft)
        }
    }
    pendingAiDraft?.let { draft ->
        AlertDialog(onDismissRequest = { pendingAiDraft = null }, title = { Text("套用記帳草稿？") },
            text = {
                val nextCategory = rememberedCategory(draft.title) ?: draft.categoryId
                fun categoryLabel(id: String?) = snapshot.categories.find { it.id == id }?.let(::categoryName).orEmpty()
                fun accountLabel(id: String?) = snapshot.accounts.find { it.id == id }?.name.orEmpty()
                val changes = listOf("金額" to (amount to draft.amountMinor?.let(Ledger::formatAmount).orEmpty()),
                    "名稱" to (title to draft.title), "分類" to (categoryLabel(categoryId) to categoryLabel(nextCategory)),
                    "付款帳戶" to (accountLabel(fromId) to accountLabel(draft.accountId)),
                    "日期" to (date to draft.date), "備註" to (note to ""))
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    changes.filter { it.second.first != it.second.second }.forEach { (label, values) ->
                        Text("$label　${values.first.ifEmpty { "空白" }} → ${values.second.ifEmpty { "空白" }}")
                    }
                    if (splitMode) Text("拆分 ${splitDrafts.size} 項 → 單一分類")
                    if (makeFavorite) Text("取消同時存為常用項目")
                    if (draft.defaultAccount || draft.defaultDate) Text(listOfNotNull("使用預設付款帳戶".takeIf { draft.defaultAccount }, "日期預設今天".takeIf { draft.defaultDate }).joinToString("、"), color = Muted)
                }
            },
            confirmButton = { TextButton(onClick = { applyAiDraft(draft) }, enabled = !busy,
                modifier = Modifier.testTag("confirm-apply-ai")) { Text("套用草稿") } },
            dismissButton = { TextButton(onClick = { pendingAiDraft = null; aiOpen = false }, enabled = !busy,
                modifier = Modifier.testTag("cancel-apply-ai")) { Text("保留目前內容") } })
    }
    if (favoritesOpen) FavoritePicker(snapshot.favorites, busy, { if (!busy) favoritesOpen = false }) { item ->
        if (!busy) {
            favoritesOpen = false
            val onlyAmount = keepEnteredAmount(item) && title.isBlank() && note.isBlank() && categoryId == null &&
                !accountChosen && !makeFavorite && favorite == null
            if (!onlyAmount && (dirty || amount.isNotBlank() || title.isNotBlank() || note.isNotBlank() || categoryId != null || splitMode))
                pendingFavoriteId = item.id
            else applyFavorite(item)
        }
    }
    pendingFavoriteId?.let { id ->
        val item = snapshot.favorites.find { it.id == id }
        AlertDialog(onDismissRequest = { if (!busy) pendingFavoriteId = null }, title = { Text("套用常用項目？") },
            text = { Text(when {
                item == null -> "這個常用項目已不存在，請重新選擇。"
                keepEnteredAmount(item) -> "保留已輸入的金額與日期，其餘內容改用「${item.title}」。"
                else -> "將以「${item.title}」取代目前內容${if (splitMode) "與拆分項目" else ""}，保留已選日期。"
            }) },
            confirmButton = { TextButton(onClick = { if (item != null) applyFavorite(item) }, enabled = !busy && item != null,
                modifier = Modifier.testTag("confirm-apply-favorite")) { Text("套用") } },
            dismissButton = { TextButton(onClick = { pendingFavoriteId = null }, enabled = !busy,
                modifier = Modifier.testTag("cancel-apply-favorite")) { Text("保留目前內容") } })
    }
    duplicatePending?.let { candidate ->
        val matches = DuplicateTransactions.matches(snapshot, candidate)
        if (previewDuplicates) TransactionPreviewSheet(snapshot, matches) { previewDuplicates = false; duplicatePending = null }
        else AlertDialog(onDismissRequest = { duplicatePending = null }, title = { Text("可能重複記帳") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("已有 ${matches.size} 筆同日、同帳戶、同金額與名稱的${typeLabel(candidate.type)}。")
                Text("${candidate.title} · NT$ ${format(candidate.amountMinor)}")
                OutlinedButton(onClick = { previewDuplicates = true }, modifier = Modifier.fillMaxWidth().testTag("duplicate-preview")) { Text("查看既有紀錄") }
            }
        }, confirmButton = { TextButton(onClick = { duplicatePending = null; save(allowDuplicate = true, continueEntry = duplicateContinue) }, enabled = !busy, modifier = Modifier.testTag("duplicate-save-anyway")) { Text("仍要儲存") } },
            dismissButton = { TextButton(onClick = { duplicatePending = null }, modifier = Modifier.testTag("duplicate-cancel")) { Text("返回編輯") } })
    }
    if (calculatorOpen) AmountCalculatorSheet(amount, { calculatorOpen = false }) { amount = it; amountEntered = true; calculatorOpen = false }
    if (leaveConfirm) AlertDialog(onDismissRequest = { leaveConfirm = false }, title = { Text("尚未儲存") }, text = { Text("這筆內容已變更，離開會放棄本次編輯。") },
        confirmButton = { TextButton(onClick = { leaveConfirm = false }, enabled = !busy) { Text("繼續編輯") } },
        dismissButton = { TextButton(onClick = { if (!busy) { leaveConfirm = false; onClose() } }, enabled = !busy) { Text("放棄離開", color = Coral) } })
    if (leaveSplitConfirm) AlertDialog(onDismissRequest = { leaveSplitConfirm = false }, title = { Text("改回單一分類？") },
        text = { Text("${splitDrafts.size} 筆拆分內容將從此表單移除，整筆金額保持不變。儲存前不會變更原交易。") },
        confirmButton = { TextButton(onClick = { splitMode = false; splitDrafts = emptyList(); leaveSplitConfirm = false; error = null }, enabled = !busy) { Text("改為單一分類") } },
        dismissButton = { TextButton(onClick = { leaveSplitConfirm = false }) { Text("保留拆分") } })
    if (dateOpen) {
        val selectedDate = runCatching { LocalDate.parse(date) }.getOrElse { today() }
        val picker = rememberDatePickerState(initialSelectedDateMillis = selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { dateOpen = false }, confirmButton = { TextButton(onClick = { picker.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }; dateOpen = false }, enabled = !busy) { Text("確認") } }, dismissButton = { TextButton(onClick = { dateOpen = false }) { Text("取消") } }) { DatePicker(picker) }
    }
}
