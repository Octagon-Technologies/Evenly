package app.splitevenly.ui.screen.expense

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.core.time.localToday
import app.splitevenly.domain.expense.CategoryDefaults
import app.splitevenly.domain.expense.CategoryHistoryEntry
import app.splitevenly.domain.expense.DuplicateCandidate
import app.splitevenly.domain.expense.GroupCategory
import app.splitevenly.domain.expense.findLikelyDuplicate
import app.splitevenly.domain.expense.guessCategory
import app.splitevenly.domain.expense.trustedReceiptDate
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.domain.receipt.looksItemized
import app.splitevenly.platform.PickSource
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvKeyboardDoneBar
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.NameMatchUi
import app.splitevenly.ui.components.currencySymbol
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.imeAndDoneBarPadding
import app.splitevenly.ui.screen.bill.BillNext
import app.splitevenly.ui.screen.bill.EditBillItemUi
import app.splitevenly.ui.screen.bill.EditBillState
import app.splitevenly.ui.screen.bill.EditBillSubmit
import app.splitevenly.ui.screen.bill.ItemizedExpenseBody
import app.splitevenly.ui.screen.bill.ScanStateSheets
import app.splitevenly.ui.screen.bill.ScanUiState
import app.splitevenly.ui.screen.bill.rememberItemizedBillState
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * 13 · Add / edit expense: one editor for every split (`design/brainstorm/unified-add-expense.html`). The
 * order never changes: receipt card, Title, Amount, How to split, then the people and the split itself.
 * The tiles switch between [DivideSplitBody] (Evenly, Percentage, and a saved By share or Exact) and
 * [ItemizedExpenseBody] (By items) in place. A scan picks Evenly or By items on its own, but only while
 * nobody has tapped a tile, and says nothing about it: the highlighted tile is the answer.
 *
 * Both bodies stay live and honest: [DivideSplitState.owed] (D-28) drives the per-participant preview and
 * is exactly what Save emits, and Save is gated until the split is well-formed (% sums to 100.00, Exact
 * sums to the total — AC-INV-001). The route maps the emitted [AddExpenseSubmit] straight onto `NewExpense`,
 * preserving the raw share inputs.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AddExpenseScreen(
    editing: Boolean = false,
    participants: List<AddParticipantUi> = DemoParticipants,
    categories: List<GroupCategory> = CategoryDefaults.all,
    currencyCode: String = "USD",
    saving: Boolean = false,
    /**
     * Set when a save the editor could not have predicted came back refused, so the tap says something
     * instead of just un-sticking the Save button. The one case today is re-denominating an expense that
     * already carries a recorded payment (R1) — the editor cannot gate the currency chip on it, because
     * whether anyone has paid is a fact only the repository holds.
     */
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
    prefill: AddExpensePrefill? = null,
    // Who was on the group's most recent expense — defaults a brand-new expense's participant selection
    // to "whoever was actually there last time" instead of the whole group. Ignored when [prefill] is set
    // (editing always wins) or when nobody in it is a current participant (a fresh/first expense).
    lastExpenseParticipantIds: Set<String> = emptySet(),
    // The group's last split method (and its percentages), so a new expense starts where the last one
    // left off. Ignored when [prefill] is set.
    rememberedSplit: RememberedSplit? = null,
    receipts: List<PickedReceiptUi> = emptyList(),
    receiptsEnabled: Boolean = false,
    receiptRead: ReceiptReadUi = ReceiptReadUi.None, // fills only empty fields; see [receiptFill]
    categoryHistory: List<CategoryHistoryEntry> = emptyList(),
    // ── By items — only on a new expense (a saved one can't become an itemized bill in place) ──
    // The scan pipeline is driven by the route: [scanState] shows progress/errors, [scanned] delivers a
    // completed draft that pre-fills the item list, and the on* callbacks pick/cancel/retry the scan.
    scanState: ScanUiState = ScanUiState.Idle,
    scanned: EditBillState? = null,
    // The pages that were scanned. They are a receipt in their own right, kept whatever the OCR made of
    // them, so they get the same strip (and the same viewer) as a hand-picked one.
    attachedReceipts: List<PickedReceiptUi> = emptyList(),
    onRemoveAttachedReceipt: (Int) -> UndoRemoval = { {} },
    // Local-file PDF rendering for the staged viewer, wired by the route (mirrors ExpenseDetailScreen).
    loadPdfPageCount: suspend (url: String) -> Int = { 0 },
    renderPdfPage: suspend (url: String, page: Int, widthPx: Int) -> ImageBitmap? = { _, _, _ -> null },
    onBack: () -> Unit = {},
    onSave: (AddExpenseSubmit) -> Unit = {},
    onSaveItemized: (EditBillSubmit) -> Unit = {},
    onScanReceipt: (PickSource) -> Unit = {},
    onCancelScan: () -> Unit = {},
    onRetryScan: () -> Unit = {},
    onDismissScan: () -> Unit = {},
    onAddPlaceholder: (String) -> Unit = {},
    onPickReceipt: (PickSource) -> Unit = {},
    onRemoveReceipt: (Int) -> UndoRemoval = { {} },
    // Runs the full itemized scan on the receipt already attached here, once its quick read says restaurant.
    onItemizeReceipt: () -> Unit = {},
    // Analytics-only hook (split_approach_chosen), fired when a split tile is tapped.
    onSplitApproachChosen: (SplitApproach) -> Unit = {},
    // Expenses a scanned receipt might repeat (this group's and one-time splits'), for the duplicate card (W4).
    duplicateCandidates: List<DuplicateCandidate> = emptyList(),
    onOpenExpense: (groupId: String, expenseId: String) -> Unit = { _, _ -> },
) {
    val c = EvenlyTheme.colors
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val focusManager = LocalFocusManager.current
    // Flips true the first time Save is tapped while incomplete — the gaps then turn red.
    var showErrors by remember { mutableStateOf(false) }
    var showReceiptSource by remember { mutableStateOf(false) }
    // Which staged receipt the full-screen viewer is open on; null = closed.
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    // Currency is editable (F2): seed from the group base, let the user pick a foreign currency.
    var currency by remember { mutableStateOf(currencyCode) }
    val symbol = currencySymbol(currency)
    var showCurrencyDialog by remember { mutableStateOf(false) }
    var categoryId by remember { mutableStateOf(prefill?.categoryId) }
    // Once someone picks a category (or an edit already has one), the guess never touches it again.
    var categoryPicked by remember { mutableStateOf(prefill?.categoryId != null) }
    var showCategoryDialog by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(prefill?.title ?: "") }
    val today = remember { Clock.System.localToday() }
    var expenseDate by remember { mutableStateOf(prefill?.expenseDate ?: today) }
    // A receipt's date fills in only until someone picks a date by hand (an edit counts as picked).
    var datePicked by remember { mutableStateOf(prefill?.expenseDate != null) }
    var showDateSheet by remember { mutableStateOf(false) }
    // Default selection: editing keeps its saved shares; a new expense defaults to whoever was on the
    // group's last expense (filtered to people still around); with no such signal, everyone's selected.
    var selected by remember {
        mutableStateOf(
            prefill?.selectedUserIds
                ?: lastExpenseParticipantIds
                    .filterTo(HashSet()) { id -> participants.any { it.userId == id } }
                    .takeIf { it.isNotEmpty() }
                ?: participants.map { it.userId }.toSet(),
        )
    }
    var known by remember { mutableStateOf(participants.map { it.userId }.toSet()) }
    var showAddDialog by remember { mutableStateOf(false) }
    // Set when "Add someone new" came from the payer picker: the person is created async, so the payer is
    // claimed once their placeholder member shows up in [participants].
    var pendingPayerName by remember { mutableStateOf<String?>(null) }
    var addingPayer by remember { mutableStateOf(false) }
    var payerId by remember { mutableStateOf(prefill?.payerUserId ?: "") }
    var showPayerDialog by remember { mutableStateOf(false) }
    var showScanSource by remember { mutableStateOf(false) }

    fun startScan(source: PickSource) = onScanReceipt(source)

    // On edit, the divide body seeds every field from the saved expense so it re-renders the exact split.
    val divide = remember { DivideSplitState(prefill, rememberedSplit.takeIf { prefill == null }) }
    val itemized = rememberItemizedBillState()
    var byItems by remember { mutableStateOf(false) }
    // A scan only picks the split while nobody has tapped a tile (an edit already has its split).
    var modeTapped by remember { mutableStateOf(editing) }
    // A saved By share or Exact split keeps a fourth tile of its own; new expenses can't pick those.
    val legacyMode = prefill?.mode?.takeIf { it == SplitMode.Share || it == SplitMode.Exact }
    // What a receipt filled in, so the field can wear a faint ✦ until someone edits it.
    var titleFromScan by remember { mutableStateOf<String?>(null) }
    var amountFromScan by remember { mutableStateOf<String?>(null) }
    var scannedItems by remember { mutableStateOf<List<EditBillItemUi>?>(null) }
    // The last quick read, kept after the route hands its pages to the item scan, for the receipt row.
    var lastRead by remember { mutableStateOf<ReceiptSummary?>(null) }
    // Set by Replace: the next read's result takes over the fields the old receipt filled, but only those
    // still holding what it filled; anything typed since stays.
    var replacing by remember { mutableStateOf(false) }

    fun clearWhatTheOldReceiptFilled() {
        if (!replacing) return
        replacing = false
        if (titleFromScan != null && title == titleFromScan) title = ""
        if (amountFromScan != null && divide.amountText == amountFromScan) divide.amountText = ""
        titleFromScan = null
        amountFromScan = null
    }

    // Leaving By items keeps the items in memory and carries their total into an empty Amount.
    fun leaveItems() {
        if (byItems && divide.amountSubunits == 0L && itemized.totalSubunits > 0) {
            divide.amountText = format2dp(itemized.totalSubunits / 100.0)
        }
        byItems = false
    }

    fun selectTile(tile: SplitTile) {
        modeTapped = true
        when (tile) {
            SplitTile.ByItems -> {
                byItems = true
                if (receiptRead is ReceiptReadUi.Read) onItemizeReceipt()
            }

            SplitTile.Evenly -> {
                leaveItems().also { divide.splitLabel = SplitMode.Even.label }
            }

            SplitTile.Percentage -> {
                leaveItems().also { divide.splitLabel = SplitMode.Percent.label }
            }

            SplitTile.Legacy -> {
                leaveItems().also { legacyMode?.let { divide.splitLabel = it.label } }
            }
        }
        onSplitApproachChosen(if (tile == SplitTile.ByItems) SplitApproach.ByItem else SplitApproach.Divide)
    }

    // A completed scan pre-fills the items + extras (never the participants). A fresh [scanned] instance
    // each time, so a re-scan replaces the list. Two or more named lines make it By items.
    LaunchedEffect(scanned) {
        scanned?.let {
            clearWhatTheOldReceiptFilled()
            // The scan's suggested name ("Dinner at Tavolo") fills an empty Title, never a typed one.
            if (title.isBlank() && it.title.isNotBlank()) {
                title = it.title
                titleFromScan = it.title
            }
            if (!datePicked) it.receiptDate?.let { d -> expenseDate = d }
            it.receiptCurrency?.let { code -> currency = code }
            itemized.applyScan(it)
            scannedItems = itemized.items
            if (!modeTapped) {
                byItems = itemized.namedItems().size >= 2
                if (!byItems && divide.amountSubunits == 0L && itemized.totalSubunits > 0) {
                    divide.amountText = format2dp(itemized.totalSubunits / 100.0)
                    amountFromScan = divide.amountText
                }
            }
        }
    }

    val effectivePayerId =
        participants.firstOrNull { it.userId == payerId }?.userId
            ?: participants.firstOrNull { it.isMe }?.userId
            ?: participants.firstOrNull()?.userId
            ?: ""
    val payer = participants.firstOrNull { it.userId == effectivePayerId }
    val payerDisplayName = payer?.name ?: "You"
    // Auto-select members that appear after a placeholder is added, without re-selecting ones the user deselected.
    LaunchedEffect(participants) {
        val fresh = participants.map { it.userId }.toSet() - known
        if (fresh.isNotEmpty()) {
            if (!editing) selected = selected + fresh
            known = known + fresh
            pendingPayerName?.let { name ->
                participants.firstOrNull { it.userId in fresh && it.name.equals(name, ignoreCase = true) }?.let {
                    payerId = it.userId
                    pendingPayerName = null
                }
            }
        }
    }

    val selectedList = participants.filter { it.userId in selected }
    val ids = selectedList.map { it.userId }
    LaunchedEffect(divide.splitLabel, selected) { divide.seed(ids, selected) }

    val isItemized = byItems
    val shownCurrency = currency
    val shownSymbol = currencySymbol(shownCurrency)
    // A restaurant bill is always "Food & Drink" — no point asking, so the Category field is hidden
    // for this path and the category is set for the user.
    LaunchedEffect(isItemized, scanned) { if (isItemized && !categoryPicked) categoryId = scanned?.categoryKey ?: "food" }

    // A finished quick read fills what is still empty. Keyed on the read itself, so it fills once.
    LaunchedEffect(receiptRead) {
        val read = receiptRead as? ReceiptReadUi.Read ?: return@LaunchedEffect
        clearWhatTheOldReceiptFilled()
        lastRead = read.summary
        val fill = receiptFill(read.summary, read.suggestedTitle, title, divide.amountSubunits)
        fill.title?.let {
            title = it
            titleFromScan = it
        }
        fill.amountText?.let {
            divide.amountText = it
            amountFromScan = it
        }
        fill.currency?.let { currency = it }
        if (!datePicked) trustedReceiptDate(read.summary.printedDate, today)?.let { expenseDate = it }
        // A restaurant or bar receipt is read again line by line, which lands it in By items.
        if (!editing && (byItems || (!modeTapped && read.summary.looksItemized()))) onItemizeReceipt()
    }
    // The category picks itself from the title (and the receipt read) until someone chooses one.
    val receiptCategory = (receiptRead as? ReceiptReadUi.Read)?.summary?.categoryKey
    LaunchedEffect(title, receiptCategory, categories, isItemized) {
        if (!categoryPicked && !isItemized) categoryId = guessCategory(title, categoryHistory, receiptCategory, categories)
    }

    val divideValid = divide.amountSubunits > 0 && title.isNotBlank() && selected.isNotEmpty() && divide.splitValid(ids)
    val itemizedValid = title.isNotBlank() && selected.isNotEmpty() && itemized.hasItem && !itemized.unnamedPrice && itemized.totalProblem == null
    val isValid = if (isItemized) itemizedValid else divideValid

    val itemError = remember { BringIntoViewRequester() }
    var itemErrorReveal by remember { mutableIntStateOf(0) }
    LaunchedEffect(itemErrorReveal) {
        if (itemErrorReveal > 0) itemError.bringIntoView()
    }

    // The Save action, shared by the top bar and the button under the totals (A4). Stays live so we can
    // validate on tap and reveal the gaps instead of leaving a dead, greyed button.
    val submit = fun(next: BillNext) {
        if (!isValid) {
            showErrors = true
            if (!isItemized || title.isBlank() || selected.isEmpty()) {
                scope.launch { scrollState.animateScrollTo(0) }
            } else {
                itemErrorReveal++
            }
            return
        }
        if (isItemized) {
            onSaveItemized(itemized.submit(title.trim(), selected, effectivePayerId, expenseDate, next).copy(currency = currency))
        } else {
            onSave(divide.submit(title.trim(), effectivePayerId, currency, categoryId, ids, expenseDate))
        }
    }

    // What the person has entered, minus what the editor fills in for itself (a guessed category, a default
    // date), so leaving can ask before throwing it away. Saved receipts are left out: removing one is
    // committed on its own, not on Save. The first composition's value is the baseline.
    val entered =
        listOf(
            title.trim(),
            expenseDate.takeIf { datePicked },
            selected,
            effectivePayerId,
            categoryId.takeIf { categoryPicked },
            currency,
            divide.amountSubunits,
            divide.mode,
            byItems,
            if (divide.amountSubunits > 0) divide.shares(ids) else null,
            receipts.filter { it.remoteUrl == null }.map { it.id },
            attachedReceipts.map { it.id },
            itemized.items.map { it.label to it.totalText },
            listOf(itemized.taxText, itemized.gratuityText, itemized.otherChargesText, itemized.tipText, itemized.discountText),
        )
    val baseline = remember { entered }
    val unsaved = entered != baseline && !saving
    var confirmDiscard by remember { mutableStateOf(false) }
    val leave = { if (unsaved) confirmDiscard = true else onBack() }
    // System back and the iOS edge swipe would otherwise drop the route without asking. Sheets opened later
    // in composition register their own handler, which wins while they are open.
    BackHandler(enabled = unsaved && !confirmDiscard) { confirmDiscard = true }
    // Drawn after everything else, so the card sits on top.
    val discardDialog: @Composable () -> Unit = {
        if (confirmDiscard) DiscardChangesDialog(editing, onDiscard = onBack, onDismiss = { confirmDiscard = false })
    }

    // The receipt row's pages: the item scan's once it has run, else the quick read's (or a saved edit's).
    val rowReceipts = if (!editing && attachedReceipts.isNotEmpty()) attachedReceipts else receipts
    val receiptKey = rowReceipts.firstOrNull()?.model
    LaunchedEffect(receiptKey, receiptRead) {
        if (attachedReceipts.isEmpty() && receiptRead !is ReceiptReadUi.Read) lastRead = null
    }
    val receiptText =
        receiptRowText(
            remote = rowReceipts.firstOrNull()?.remoteUrl != null,
            read = receiptRead,
            merchant = lastRead?.merchantName ?: scanned?.merchantName,
            printedDate = lastRead?.printedDate?.let { trustedReceiptDate(it, today) } ?: scanned?.receiptDate,
            printedTime = lastRead?.printedTime ?: scanned?.printedTime,
            scanning = scanState is ScanUiState.Working,
            itemsLine = if (isItemized && scanned != null && itemized.hasItem) itemsLine(itemized, shownCurrency) else null,
        )

    // "Add anyway" hides the card for that match only; a different match (a new receipt) shows again.
    var dismissedDuplicate by remember { mutableStateOf<String?>(null) }
    val duplicate =
        receiptFingerprint(
            if (attachedReceipts.isNotEmpty()) lastRead else (receiptRead as? ReceiptReadUi.Read)?.summary,
            scanned.takeIf { attachedReceipts.isNotEmpty() },
            today,
        )?.takeIf { !editing && rowReceipts.isNotEmpty() }
            ?.let { findLikelyDuplicate(it, duplicateCandidates, today, currencyCode) }
            ?.takeIf { it.expenseId != dismissedDuplicate }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
            EvTopBar(
                title = if (editing) "Edit expense" else "New expense",
                navIcon = { EvIconButton(if (editing) EvIcons.Close else EvIcons.Back, leave) },
                actions = { TopBarSaveButton(saving) { submit(BillNext.Choose) } },
            )
            EditorNotice(notice, onDismissNotice)
            Column(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) }
                    // Before verticalScroll: shrinking the viewport (rather than padding the content) is
                    // what makes the scroller's bring-into-view land a focused field above the Done bar.
                    .imeAndDoneBarPadding()
                    .verticalScroll(scrollState)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // ── receipt card first: one read fills the title, amount and split below it ──
                if (receiptsEnabled) {
                    EditorReceiptSection(
                        editing = editing,
                        rowReceipts = rowReceipts,
                        receipts = receipts,
                        attachedReceipts = attachedReceipts,
                        text = receiptText,
                        // In By items a receipt is read line by line straight away; otherwise the quick read decides.
                        onSource = { source ->
                            if (isItemized) {
                                lastRead = null
                                startScan(source)
                            } else {
                                onPickReceipt(source)
                            }
                        },
                        onAddMore = { showReceiptSource = true },
                        onRemoveReceipt = onRemoveReceipt,
                        onRemoveAttachedReceipt = onRemoveAttachedReceipt,
                        onOpen = { viewerIndex = it },
                        // Same source choice as attaching; a pick swaps the receipt and reads it again, and a
                        // cancelled picker leaves the old one exactly as it was.
                        onReplace = {
                            replacing = true
                            if (isItemized) showScanSource = true else showReceiptSource = true
                        },
                        onCancelRead = onCancelScan,
                    )
                }
                duplicate?.let { match ->
                    DuplicateExpenseCard(
                        match = match,
                        today = today,
                        onAddAnyway = { dismissedDuplicate = match.expenseId },
                        onOpen = { onOpenExpense(match.groupId, match.expenseId) },
                    )
                }

                TitleWithDateRow(expenseDate, today, onDateClick = { showDateSheet = true }) {
                    EvTextField(
                        title,
                        { title = it },
                        placeholder = "What was it for?",
                        isError = showErrors && title.isBlank(),
                        trailing = if (titleFromScan != null && title == titleFromScan) ({ ScanSpark() }) else null,
                    )
                }
                if (showErrors && title.isBlank()) Text("Give it a title", color = c.danger, fontSize = 12.sp)

                // By items has no Amount to type: the total adds up under the items. The field folds away
                // rather than sitting there read-only, which read as one more thing to fill in.
                AnimatedVisibility(
                    visible = !isItemized,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AmountField(
                            amountText = divide.amountText,
                            onAmount = { divide.amountText = it },
                            symbol = shownSymbol,
                            currency = shownCurrency,
                            onCurrencyClick = { showCurrencyDialog = true },
                            fromScan = amountFromScan != null && divide.amountText == amountFromScan,
                            isError = showErrors && divide.amountSubunits <= 0,
                        )
                        if (showErrors && divide.amountSubunits <= 0) Text("Enter an amount", color = c.danger, fontSize = 12.sp)
                    }
                }

                SplitModeTiles(
                    selected = if (isItemized) SplitTile.ByItems else divide.mode.tile(),
                    onSelect = ::selectTile,
                    showByItems = !editing,
                    legacyMode = legacyMode,
                )

                PeopleAndPayerRows(
                    participants = participants,
                    selected = selected,
                    onSelected = { selected = it },
                    showErrors = showErrors,
                    onAddClick = { showAddDialog = true },
                    category = categories.firstOrNull { it.key == categoryId },
                    showCategory = !isItemized,
                    onCategoryClick = { showCategoryDialog = true },
                    payerName = payerDisplayName,
                    payerIsMe = payer?.isMe == true,
                    onPayerClick = { showPayerDialog = true },
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isItemized) {
                        ItemizedExpenseBody(
                            state = itemized,
                            symbol = shownSymbol,
                            currencyCode = shownCurrency,
                            attachedReceipts = attachedReceipts,
                            onRemoveAttachedReceipt = onRemoveAttachedReceipt,
                            onOpenAttachedReceipt = { viewerIndex = it },
                            showErrors = showErrors,
                            saving = saving,
                            saveLabel = "Save & continue",
                            onSave = { submit(BillNext.Choose) },
                            errorModifier = Modifier.bringIntoViewRequester(itemError),
                            showReceipts = false,
                            reading = scanState is ScanUiState.Working,
                        )
                    } else {
                        DivideSplitBody(
                            state = divide,
                            selectedList = selectedList,
                            currency = currency,
                            symbol = symbol,
                            saving = saving,
                            onSave = { submit(BillNext.Choose) },
                        )
                    }
                }
            }
        }
        val overlayOpen =
            showAddDialog || showReceiptSource || showCurrencyDialog || showCategoryDialog ||
                showPayerDialog || showScanSource || showDateSheet || viewerIndex != null
        EvKeyboardDoneBar(
            onDone = { focusManager.clearFocus() },
            modifier = Modifier.align(Alignment.BottomCenter),
            visible = !overlayOpen,
        )
    }

    if (showDateSheet) {
        ExpenseDateSheet(
            date = expenseDate,
            today = today,
            onPick = {
                expenseDate = it
                datePicked = true
            },
            onDismiss = { showDateSheet = false },
        )
    }

    if (showAddDialog) {
        AddParticipantSheet(
            title = if (addingPayer) "Who paid?" else "Add a participant",
            existing = participants.map { NameMatchUi(it.userId, it.name) },
            onPickExisting = { id ->
                if (addingPayer) payerId = id
                selected = selected + id
                known = known + id
            },
            onAdd = { name ->
                if (addingPayer) pendingPayerName = name
                onAddPlaceholder(name)
            },
            onDismiss = {
                showAddDialog = false
                addingPayer = false
            },
        )
    }

    if (showReceiptSource) {
        ReceiptSourceSheet(onPick = onPickReceipt, onDismiss = { showReceiptSource = false })
    }

    if (showCurrencyDialog) {
        CurrencySheet(currency = currency, onPick = { currency = it }, onDismiss = { showCurrencyDialog = false })
    }

    if (showCategoryDialog) {
        CategorySheet(
            categories = categories,
            categoryId = categoryId,
            onPick = {
                categoryId = it
                categoryPicked = true
            },
            onDismiss = { showCategoryDialog = false },
        )
    }

    if (showPayerDialog) {
        PayerSheet(
            participants = participants,
            effectivePayerId = effectivePayerId,
            onPickMember = { id ->
                payerId = id
                // A member who paid is part of the split by default — add them (still removable below).
                selected = selected + id
                known = known + id
            },
            onAddSomeoneNew = {
                addingPayer = true
                showAddDialog = true
            },
            onDismiss = { showPayerDialog = false },
        )
    }

    // The staged viewer covers the editor, so it renders last and outside the scrolling Column. It shows
    // the same pages as the receipt row.
    val viewable = rowReceipts
    // Close it if the receipt it was showing got removed underneath it.
    LaunchedEffect(viewable.size) {
        if ((viewerIndex ?: -1) >= viewable.size) viewerIndex = null
    }
    viewerIndex?.takeIf { it in viewable.indices }?.let { index ->
        StagedReceiptViewer(
            receipts = viewable,
            initialIndex = index,
            loadPdfPageCount = loadPdfPageCount,
            renderPdfPage = renderPdfPage,
            onClose = { viewerIndex = null },
        )
    }

    // ── itemized scan sheets: source picker + progress/error, driven by the route's scan state ──
    if (showScanSource) {
        ScanSourceSheet(
            onScan = { source ->
                if (replacing) lastRead = null
                startScan(source)
            },
            onDismiss = { showScanSource = false },
        )
    }
    // Progress shows in the receipt card; only a failed read still needs the sheet, for its next steps.
    ScanStateSheets(
        scanState = scanState.takeIf { it is ScanUiState.Failed } ?: ScanUiState.Idle,
        onCancel = onCancelScan,
        onRetry = onRetryScan,
        onManual = onDismissScan,
        onPickAgain = {
            onDismissScan()
            showScanSource = true
        },
    )

    discardDialog()
}
