@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.focus.onFocusChanged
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


@Composable
internal fun TransactionEditor(
    snapshot: LedgerSnapshot, original: Transaction?, favorite: Favorite?, favoriteOnly: Boolean,
    autoKeyboard: Boolean, busy: Boolean, feedback: String?, onClose: () -> Unit,
    onSave: (Transaction, Boolean) -> Unit, onSaveFavorite: (Favorite) -> Unit, onDelete: () -> Unit,
    seed: Transaction? = null, onDuplicate: ((Transaction) -> Unit)? = null, onRefund: ((Transaction) -> Unit)? = null,
    accountShortcut: Account? = null, ai: AiViewModel? = null, billingMonth: String? = null,
    onSaveAndContinue: ((Transaction, Boolean) -> Unit)? = null,
    onCreateCategory: ((Category) -> Unit)? = null, onCreateAccount: ((Account) -> Unit)? = null,
    lastEntryMessage: String? = null,
    onCommitEntry: ((Transaction, Boolean, Boolean, () -> Unit) -> Unit)? = null,
    onEditPrevious: (() -> Unit)? = null, nestedEdit: Boolean = false
) {
    // Reuse the editor for a template, but never reuse the transaction's ID, date or metadata.
    val history = seed?.takeIf { favoriteOnly && canSaveTemplate(it) }
    val preset = favorite ?: history?.let {
        Favorite("", it.title, it.type, null, it.fromAccountId, it.toAccountId, it.categoryId, it.note)
    }
    val initial = original ?: seed.takeUnless { favoriteOnly }
    if (initial?.type == TransactionType.REFUND) {
        RefundEditor(snapshot, initial, original != null, busy, feedback, onClose, { onSave(it, false) }, onDelete)
        return
    }
    val initialType = initial?.type ?: preset?.type ?: accountShortcut?.let { if (it.kind == AccountKind.CREDIT) TransactionType.REPAYMENT else TransactionType.TRANSFER } ?: TransactionType.EXPENSE
    val initialDate = rememberSaveable { initial?.date ?: today().toString() }
    val initialAmount = (initial?.amountMinor ?: preset?.amountMinor)?.let(Ledger::inputAmount).orEmpty()
    val initialTitle = initial?.title ?: preset?.title ?: accountShortcut?.let { typeLabel(initialType) }.orEmpty()
    val initialNote = initial?.note ?: preset?.note.orEmpty()
    val originalCategories = initial?.let { tx -> tx.splits.map { it.categoryId }.toSet() + listOfNotNull(tx.categoryId) }.orEmpty()
    val availableCategories = snapshot.categories.filter { !it.archived || it.id in originalCategories }
    val initialCategory = (initial?.categoryId ?: preset?.categoryId)?.takeIf { id -> availableCategories.any { it.id == id } }
    val availableAccounts = LedgerInsights.preferredAccounts(snapshot.accounts.filter { !it.archived || (initial != null && (it.id == initial.fromAccountId || it.id == initial.toAccountId)) })
    val defaultId = rememberExpenseAccount(snapshot)
    val expenseDefault = availableAccounts.firstOrNull { !it.archived && it.id == defaultId }
        ?: LedgerInsights.defaultExpenseAccount(availableAccounts)
    fun fromOptionsFor(kind: TransactionType) = availableAccounts.filter { kind == TransactionType.EXPENSE || it.kind != AccountKind.CREDIT }
    fun toOptionsFor(kind: TransactionType, from: String?) = availableAccounts.filter { it.id != from && if (kind == TransactionType.REPAYMENT) it.kind == AccountKind.CREDIT else it.kind != AccountKind.CREDIT }
    val initialFromOptions = fromOptionsFor(initialType)
    val initialFrom = if (accountShortcut != null) accountShortcut.id.takeIf { accountShortcut.kind != AccountKind.CREDIT } else if (initialType == TransactionType.INCOME) null else
        (initial?.fromAccountId ?: preset?.fromAccountId)?.takeIf { id -> initialFromOptions.any { it.id == id } }
            ?: if (preset != null) null else if (initialType == TransactionType.EXPENSE) expenseDefault?.id else initialFromOptions.firstOrNull()?.id
    val initialToOptions = toOptionsFor(initialType, initialFrom)
    val initialTo = if (accountShortcut != null) accountShortcut.id.takeIf { accountShortcut.kind == AccountKind.CREDIT } else if (initialType == TransactionType.EXPENSE) null else
        (initial?.toAccountId ?: preset?.toAccountId)?.takeIf { id -> initialToOptions.any { it.id == id } } ?: if (preset != null) null else initialToOptions.firstOrNull()?.id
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
    var requireAccountChoice by rememberSaveable { mutableStateOf(preset != null) }
    val categoryPicker = rememberSaveable { mutableStateOf(false) }
    val accountPicker = rememberSaveable { mutableStateOf(false) }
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
    val initialValues = EntryDraft(initialType, initialAmount, initialTitle, initialDate.takeUnless { favoriteOnly },
        initialFrom, initialTo, initialCategory, initialNote, initialParts.isNotEmpty(), initialParts, false)
    val currentValues = EntryDraft(type, amount, title, date.takeUnless { favoriteOnly }, fromId, toId,
        categoryId.takeIf { type == TransactionType.EXPENSE && !splitMode }, note, splitMode, splitDrafts, makeFavorite)
    val appContext = LocalContext.current.applicationContext
    val rules = remember(appContext) { EntryTitleRules(appContext) }
    val ruleKey = rules.key(title)
    val canSetRule = onCommitEntry != null && !favoriteOnly && original == null &&
        type == TransactionType.EXPENSE && !splitMode && ruleKey.isNotBlank()
    val canSetAccount = canSetRule && shortcuts && foreign == null
    // A selection belongs to the current target only. Never transfer it to a changed title or ID.
    var drafts by rememberSaveable { mutableStateOf<Map<TransactionType, TypeDraft>>(emptyMap()) }
    var pendingCategory by rememberSaveable { mutableStateOf<PendingTitleRule?>(null) }
    var pendingAccount by rememberSaveable { mutableStateOf<PendingTitleRule?>(null) }
    val categoryChange = pendingCategory?.choiceFor(ruleKey, categoryId)?.takeIf { canSetRule }
    val accountChange = pendingAccount?.choiceFor(ruleKey, fromId)?.takeIf { canSetAccount }
    // Only expense drafts have title rules. Keep those choices while another form is visible.
    if (type == TransactionType.EXPENSE) {
        if (pendingCategory != null && categoryChange == null) SideEffect { pendingCategory = null }
        if (pendingAccount != null && accountChange == null) SideEffect { pendingAccount = null }
    }
    val dirty = seed != null || drafts.values.any { draft ->
        draft.form.amount.isNotBlank() || draft.form.title.isNotBlank() || draft.form.note.isNotBlank() ||
            draft.form.foreign != null || draft.form.category != null || draft.form.accountChosen
    } || categoryChange != null || accountChange != null ||
        remember(initialValues) { initialValues.normalized() } !=
        remember(currentValues) { currentValues.normalized() } || foreign != initial?.foreignCard
    val rateStore = remember(appContext) { ReferenceFxStore(appContext) }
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
    fun rememberedCategory(name: String): String? = rules.category(name, snapshot.categories)
    var categoryFromName by rememberSaveable { mutableStateOf(false) }
    var accountChosen by rememberSaveable { mutableStateOf(false) }
    var creatingCategoryFor by rememberSaveable { mutableStateOf<String?>(null) }
    var creatingToAccount by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var pendingCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    fun accountForName(name: String, fallback: String?) = rules.account(name, snapshot.accounts, fallback)
    fun selectPayment(id: String) {
        accountChosen = true
        fromId = id
    }
    fun defaultsFor(value: String): EntryDefaults? {
        if (!shortcuts || initial != null || favorite != null) return null
        return resolveEntryDefaults(
            EntryDefaults(categoryId, categoryFromName, fromId), rememberedCategory(value),
            accountForName(value, expenseDefault?.id),
            keepAccount = accountChosen || requireAccountChoice || foreign != null
        )
    }
    fun previewName(value: String): String {
        val next = defaultsFor(value) ?: return "只填入名稱"
        val category = availableCategories.find { it.id == next.category }
        val account = fromOptions.find { it.id == next.account }
        val categoryText = category?.let {
            (if (!next.categoryFromName) "保留 " else "") + categoryName(it)
        } ?: "待選分類"
        val accountText = account?.let {
            (if (accountChosen || requireAccountChoice || foreign != null) "保留 " else "") + it.name
        } ?: "待選帳戶"
        return "$categoryText · $accountText"
    }
    fun updateTitle(value: String) {
        title = value
        defaultsFor(value)?.let { resolved ->
            categoryId = resolved.category
            categoryFromName = resolved.categoryFromName
            fromId = resolved.account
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
    fun restoreForm(previous: ExpenseForm) {
        amount = previous.amount; title = previous.title; date = previous.date; fromId = previous.from
        categoryId = previous.category; categoryFromName = previous.categoryFromName; note = previous.note
        noteExpanded = previous.expandedNote; splitMode = previous.split; splitDrafts = previous.parts
        makeFavorite = previous.favorite; requireAccountChoice = previous.requireAccount
        foreign = previous.foreign; requestRate = previous.requestRate
        accountChosen = previous.accountChosen
        amountEntered = previous.amountEntered
    }
    fun undoFill() {
        restoreForm(undoBefore ?: return)
        undoBefore = null; undoAfter = null; aiDefaults = ""
    }
    fun selectType(option: TransactionType) {
        if (type == option || splitMode) return
        val old = TypeDraft(expenseForm(), toId)
        val previous = drafts[option]
        drafts = (drafts - option) + (type to old)
        if (previous != null) {
            restoreForm(previous.form)
            toId = previous.destination
        } else {
            // The first switch keeps a plain amount, but never reuses a card estimate as income.
            if (foreign != null) { amount = ""; amountEntered = false }
            foreign = null; requestRate = false; categoryFromName = false; accountChosen = false
            requireAccountChoice = false; fromId = null; toId = null; categoryId = null
            makeFavorite = false
        }
        type = option
        error = null; errorField = null; errorPartId = null
    }
    fun replaceTypeDraft(target: TransactionType) {
        // Only switching back to the original draft should restore its pending title rules.
        drafts = drafts - target
        if (target == TransactionType.EXPENSE || type == TransactionType.EXPENSE) {
            pendingCategory = null
            pendingAccount = null
        }
        type = target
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
                amount = Ledger.inputAmount(estimate)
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
            accountShortcut != null || requireAccountChoice || accountChosen -> null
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
            amount = item.amountMinor?.let(Ledger::inputAmount).orEmpty()
            amountEntered = false
        }
        foreign = null; requestRate = false
        requireAccountChoice = true
        categoryFromName = false
        undoAfter = null; undoBefore = null
        replaceTypeDraft(item.type)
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
        replaceTypeDraft(TransactionType.EXPENSE)
        amount = draft.amountMinor?.let(Ledger::inputAmount).orEmpty()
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

    fun checkField(field: Int, partId: String? = null) =
        currentValues.checkField(field, toOptions.isNotEmpty(), partId)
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
            val minor = currentValues.checkedAmount()
            field = 1
            checkField(1)
            val cleanFrom = if (type == TransactionType.INCOME) null else fromId
            val cleanTo = if (type == TransactionType.EXPENSE) null else toId
            val cleanCategory = if (type == TransactionType.EXPENSE && !splitMode) categoryId else null
            field = 2
            val parts = if (splitMode) validatedSplits(splitDrafts, requireNotNull(minor)) else {
                checkField(2)
                emptyList()
            }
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
                val commitRules = if (canSetRule && !duplicate)
                    rules.afterSave(tx, categoryChange, accountChange.takeIf { canSetAccount }) else null
                val saveTemplate = makeFavorite && !splitMode
                when {
                    duplicate -> onDuplicate?.invoke(tx)
                    commitRules != null && onCommitEntry != null -> onCommitEntry(tx, saveTemplate, continueEntry, commitRules)
                    continueEntry && onSaveAndContinue != null -> onSaveAndContinue(tx, saveTemplate)
                    else -> onSave(tx, saveTemplate)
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
        if (nestedEdit) "修改上一筆" else if (favoriteOnly) { if (favorite == null) "新增常用項目" else "編輯常用項目" } else if (seed != null) "複製一筆" else if (accountShortcut != null) typeLabel(type) else if (original == null) "記一筆" else "編輯交易",
        requestClose, closeEnabled = !busy,
        actions = {
            if (!nestedEdit && !favoriteOnly && original == null) {
                val dismissInput = inputDismissAction()
                IconButton(onClick = { dismissInput(); initialFocusHandled = true; favoritesOpen = true },
                    enabled = !busy, modifier = Modifier.testTag("entry-apply-favorite")) {
                    Icon(Icons.Default.Bookmarks, "套用常用範本")
                }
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
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val canUndo = undoAfter != null && type == TransactionType.EXPENSE && undoAfter == expenseForm()
                    if (shortcuts && foreign == null && !canUndo) {
                        EntrySelectionSummary(availableCategories.find { it.id == categoryId },
                            fromOptions.find { it.id == fromId }, date, !busy,
                            onCategory = {
                                dismissInput()
                                if (availableCategories.isEmpty() && onCreateCategory != null) creatingCategoryFor = ""
                                else categoryPicker.value = true
                            },
                            onAccount = {
                                dismissInput()
                                if (fromOptions.isEmpty() && onCreateAccount != null) creatingToAccount = false
                                else accountPicker.value = true
                            }, onDate = { dismissInput(); dateOpen = true })
                    }
                    if (canUndo) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(if (aiDefaults.isEmpty()) "已填入 AI 草稿" else "已填入 · $aiDefaults", Modifier.weight(1f), color = Muted)
                            TextButton(onClick = ::undoFill, enabled = !busy, modifier = Modifier.testTag("undo-ai-entry")) { Text("撤回") }
                        }
                    }
                    if (errorField == null) FieldErrorText(error, "transaction-form-error")
                    feedback?.let { Text(it, color = Coral, style = MaterialTheme.typography.bodySmall) }
                    PreviousEntryFeedback(lastEntryMessage.takeIf { error == null && feedback == null }, !busy,
                        onEditPrevious?.let { edit -> { dismissInput(); edit() } })
                    EntryActions(busy, favoriteOnly, quickEntry && onSaveAndContinue != null, nestedEdit) { again ->
                        if (!again) dismissInput()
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
                if (initialFocusHandled || !windowFocused) return@LaunchedEffect
                focus.requestFocus()
                withFrameNanos { }
                if (initialFocusHandled || !windowFocused) return@LaunchedEffect
                keyboard?.show()
                initialFocusHandled = true
            }
        }
        EntryTypeSelector(type, busy, splitMode, ::selectType)
        if (type != TransactionType.EXPENSE && drafts[TransactionType.EXPENSE]?.form?.foreign != null) {
            Text("切回支出可繼續外幣刷卡草稿。儲存只會保留目前這一筆。", color = Caution,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("foreign-draft-retained"))
        }
        OutlinedTextField(
            amount, { requestRate = false; amount = it; amountEntered = true },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).bringIntoViewRequester(anchors[0])
                .testTag(if (nestedEdit) "previous-entry-amount" else "entry-amount"),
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
        if (history != null) {
            val originalText = Ledger.inputAmount(history.amountMinor)
            FilterChip(selected = amount == originalText, enabled = !busy,
                onClick = { amount = if (amount == originalText) "" else originalText; dismissInput() },
                label = { Text("沿用原金額 NT$ ${format(history.amountMinor)}") },
                modifier = Modifier.testTag("template-original-amount"))
        }
        QuickNamesRow(snapshot.quickNames, title, !busy, ::previewName) { name ->
            initialFocusHandled = true
            updateTitle(name)
            dismissInput()
        }
        val quickExpense = remember(title, amount, type, splitMode, favoriteOnly, initial, favorite) {
            if (type == TransactionType.EXPENSE && amount.isBlank() && !splitMode && !favoriteOnly && initial == null && favorite == null)
                QuickExpense.parse(title) else null
        }
        val foreignInput = if (type == TransactionType.EXPENSE && amount.isBlank() && !favoriteOnly && initial == null &&
            !splitMode && creditCards.isNotEmpty()) ForeignExpenseInput.parse(title) else null
        fun fillQuickExpense() {
            initialFocusHandled = true
            foreignInput?.let { value -> startForeign(value.charge); updateTitle(value.name) }
            quickExpense?.let { value ->
                amount = Ledger.inputAmount(value.amountMinor)
                amountEntered = true
                updateTitle(value.title)
            }
            dismissInput()
        }
        // Pin the action to the focused field so the IME cannot push a separate chip below the fold.
        OutlinedTextField(title, ::updateTitle, Modifier.fillMaxWidth().onFocusChanged {
            if (it.isFocused) initialFocusHandled = true
        }.focusRequester(titleFocus).bringIntoViewRequester(anchors[1]).testTag("entry-title"),
            label = { Text("項目名稱") },
            placeholder = { Text(if (type == TransactionType.EXPENSE && amount.isBlank()) "例如：午餐 120" else "例如：午餐") },
            trailingIcon = if (quickExpense != null || foreignInput != null) { {
                val label = if (foreignInput != null) "填入 ${foreignInput.charge.currency} ${foreignInput.charge.originalText()}"
                    else "填入名稱與金額"
                TextButton(onClick = ::fillQuickExpense, enabled = !busy,
                    modifier = Modifier.testTag(if (foreignInput != null) "quick-foreign-fill" else "quick-expense-fill")
                        .semantics { contentDescription = label }) { Text("填入") }
            } } else null,
            singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { fillQuickExpense() }), enabled = !busy)
        foreign?.let { charge ->
            ForeignChargeDetails(charge, amount, date, requestRate, !busy, onChange = { requestRate = false; foreign = it },
                onEditOriginal = { dismissInput(); fxDialog = true }, onRequestRate = { amount = ""; requestRate = true }, billingMonth = billingMonth)
        }
        FieldErrorText(error.takeIf { errorField == 1 }, "transaction-form-error")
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
                        onCreate = if (onCreateCategory != null) ({ creatingCategoryFor = "" }) else null,
                        pickerOpen = categoryPicker, onSelect = ::selectCategory)
                    if (canSetRule && categoryId != null) {
                        val stored = remember(ruleKey, categoryId, snapshot.categories) { rememberedCategory(ruleKey) == categoryId }
                        val checked = categoryChange ?: stored
                        FilterChip(checked, {
                            pendingCategory = categoryId?.takeIf { checked == stored }?.let { PendingTitleRule(ruleKey, it, !checked) }
                        }, label = { Text(when (categoryChange) {
                            true -> "儲存後記住此分類"
                            false -> "儲存後取消記住此分類"
                            null -> "下次自動帶入此分類"
                        }) }, enabled = !busy, modifier = Modifier.testTag("remember-title-category"))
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
                onCreate = if (onCreateAccount != null) ({ creatingToAccount = false }) else null,
                pickerOpen = accountPicker) { selectPayment(it.id) }
            if (type != TransactionType.EXPENSE) AccountField(if (type == TransactionType.REPAYMENT) "還款信用卡" else "收款帳戶", toOptions.find { it.id == toId }, toOptions, !busy,
                onCreate = if (onCreateAccount != null) ({ creatingToAccount = true }) else null) { toId = it.id }
            if (canSetAccount && snapshot.accounts.any { it.id == fromId && !it.archived }) {
                val stored = remember(ruleKey, fromId, snapshot.accounts) { rules.account(ruleKey, snapshot.accounts) == fromId }
                val checked = accountChange ?: stored
                FilterChip(checked, {
                    pendingAccount = fromId?.takeIf { checked == stored }?.let { PendingTitleRule(ruleKey, it, !checked) }
                }, label = { Text(when (accountChange) {
                    true -> "儲存後記住此付款帳戶"
                    false -> "儲存後取消記住此付款帳戶"
                    null -> "下次自動帶入此付款帳戶"
                }) }, enabled = !busy, modifier = Modifier.testTag("remember-title-account"))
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
        if (!nestedEdit && original?.type == TransactionType.EXPENSE && onRefund != null) {
            val refunds = Refunds.linked(snapshot, original.id)
            if (refunds.isNotEmpty()) ExpandableDetails("退款紀錄 · ${refunds.size} 筆", "entry-refunds") {
                refunds.forEach { Text("${it.date} · ${snapshot.accounts.find { a -> a.id == it.toAccountId }?.name.orEmpty()} · ${moneyFormatter()(it.amountMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall) }
            }
            val remaining = Refunds.remaining(snapshot, original).sumOf { it.amountMinor }
            OutlinedButton(onClick = { dismissInput(); if (dirty) { errorField = null; error = "請先儲存變更，再新增退款。" } else onRefund(original) }, enabled = !busy && remaining > 0,
                modifier = Modifier.fillMaxWidth().testTag("add-refund")) { Text(if (remaining > 0) "新增退款" else "已全額退款") }
        }
        if (!nestedEdit && original != null && onDuplicate != null) OutlinedButton(onClick = { dismissInput(); save(duplicate = true) }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("duplicate-transaction")) {
            Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("複製一筆")
        }
        if (!nestedEdit && original != null) TextButton(onClick = { dismissInput(); onDelete() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.DeleteOutline, null, tint = Coral); Spacer(Modifier.width(8.dp)); Text("刪除交易", color = Coral) }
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
        ConfirmAiDraft(snapshot, currentValues, draft, rememberedCategory(draft.title) ?: draft.categoryId, busy,
            cancel = { pendingAiDraft = null; aiOpen = false }, apply = { applyAiDraft(draft) })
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
        ConfirmFavorite(item, item != null && keepEnteredAmount(item), splitMode, busy,
            cancel = { pendingFavoriteId = null }, apply = ::applyFavorite)
    }
    duplicatePending?.let { candidate ->
        ConfirmDuplicate(snapshot, candidate, busy, cancel = { duplicatePending = null }) {
            duplicatePending = null
            save(allowDuplicate = true, continueEntry = duplicateContinue)
        }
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
