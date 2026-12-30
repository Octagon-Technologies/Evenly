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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.snapshots.Snapshot
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.screen.bill.ScanMergeMode
import app.splitevenly.ui.screen.bill.mergeReceiptScan
import app.splitevenly.ui.screen.bill.hasReceiptDraftEntries
import app.splitevenly.ui.screen.bill.isComplete
import app.splitevenly.ui.screen.bill.isUntouched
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
import app.splitevenly.platform.PickSource
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvKeyboardDoneBar
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.screen.bill.PickerPersonUi
import app.splitevenly.ui.components.currencySymbol
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.imeAndDoneBarPadding
import app.splitevenly.ui.screen.bill.BillNext
import app.splitevenly.ui.screen.bill.EditBillState
import app.splitevenly.ui.screen.bill.EditBillSubmit
import app.splitevenly.ui.screen.bill.ItemCheck
import app.splitevenly.ui.screen.bill.ItemizedExpenseBody
import app.splitevenly.ui.screen.bill.settleScan
import app.splitevenly.ui.screen.bill.ItemizedBillState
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
    // Who starts ticked on a brand-new expense ([startingParticipants]). Ignored when [prefill] is set
    // (editing always wins); everyone starts ticked when nobody in it is a current participant.
    startingParticipantIds: Set<String> = emptySet(),
    // The group's last split method (and its percentages), so a new expense starts where the last one
    // left off. Ignored when [prefill] is set.
    rememberedSplit: RememberedSplit? = null,
    receipts: List<PickedReceiptUi> = emptyList(),
    receiptsEnabled: Boolean = false,
    receiptRead: ReceiptReadUi = ReceiptReadUi.None, // fills only empty fields; see [receiptFill]
    categoryHistory: List<CategoryHistoryEntry> = emptyList(),
    // ── By items — only on a new expense (a saved one can't become an itemized bill in place) ──
    // The route owns the read, and delivers a one-shot handoff once the card is ready to close.
    readingCard: ReceiptReadingUi? = null,
    receiptHandoff: ReceiptHandoff? = null,
    onConsumeHandoff: (Long) -> Boolean = { false },
    // Set while the scanned items are a first draft whose full read is still to come.
    itemCheck: ItemCheck? = null,
    onConsumeCheck: (Long) -> Boolean = { false },
    // Tells the reader if a scan would land on items already here, which it then reads in full before asking.
    onHasItems: (Boolean) -> Unit = {},
    onReadFirstFrame: (Long) -> Unit = {},
    receiptUnreadable: Boolean = false,
    scanned: EditBillState? = null,
    // The pages that were scanned. They are a receipt in their own right, kept whatever the OCR made of
    // them, so they get the same strip (and the same viewer) as a hand-picked one.
    attachedReceipts: List<PickedReceiptUi> = emptyList(),
    onRemoveAttachedReceipt: (Int) -> UndoRemoval? = { null },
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
    onAddPlaceholder: suspend (String) -> String? = { null },
    onPickReceipt: (PickSource) -> Unit = {},
    onRemoveReceipt: (Int) -> UndoRemoval? = { null },
    // Runs the full itemized scan on the receipt already attached here, once its quick read says restaurant.
    onItemizeReceipt: () -> Unit = {},
    // False once someone has said no to AI: the card then offers to add a receipt, not to fill anything in.
    readsWithAi: Boolean = true,
    receiptUnread: Boolean = false,
    onReadReceipt: (itemsOnly: Boolean) -> Unit = {},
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
    val titleFocus = remember { FocusRequester() }
    val amountFocus = remember { FocusRequester() }
    val locked = readingCard != null
    var currencyPicked by rememberSaveable { mutableStateOf(prefill != null) }
    // Flips true the first time Save is tapped while incomplete — the gaps then turn red.
    var showErrors by remember { mutableStateOf(false) }
    var showReceiptSource by remember { mutableStateOf(false) }
    // Which staged receipt the full-screen viewer is open on; null = closed.
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    // Currency is editable (F2): seed from the group base, let the user pick a foreign currency.
    var currency by rememberSaveable { mutableStateOf(currencyCode) }
    val symbol = currencySymbol(currency)
    var showCurrencyDialog by remember { mutableStateOf(false) }
    var categoryId by rememberSaveable { mutableStateOf(prefill?.categoryId) }
    // Once someone picks a category the guess never touches it again. A saved expense also remembers an
    // explicitly cleared category.
    var categoryPicked by rememberSaveable { mutableStateOf(editing || prefill?.categoryId != null) }
    var showCategoryDialog by remember { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf(prefill?.title ?: "") }
    val today = remember { Clock.System.localToday() }
    var expenseDate by rememberSaveable { mutableStateOf(prefill?.expenseDate ?: today) }
    // A receipt's date fills in only until someone picks a date by hand (an edit counts as picked).
    var datePicked by rememberSaveable { mutableStateOf(prefill?.expenseDate != null) }
    var showDateSheet by remember { mutableStateOf(false) }
    // Default selection: editing keeps its saved shares; a new expense takes the route's starting
    // set (filtered to people still around); with no such signal, everyone's selected.
    var selected by rememberSaveable {
        mutableStateOf(
            prefill?.selectedUserIds
                ?: startingParticipantIds
                    .filterTo(HashSet()) { id -> participants.any { it.userId == id } }
                    .takeIf { it.isNotEmpty() }
                ?: participants.map { it.userId }.toSet(),
        )
    }
    var known by rememberSaveable { mutableStateOf(participants.map { it.userId }.toSet()) }
    var showAddDialog by remember { mutableStateOf(false) }
    var payerId by rememberSaveable { mutableStateOf(prefill?.payerUserId ?: "") }
    var showPayerDialog by remember { mutableStateOf(false) }
    var showScanSource by remember { mutableStateOf(false) }

    val openReceipt = rememberOpenReceiptSheet { showReceiptSource = true }
    val openScan = rememberOpenReceiptSheet { showScanSource = true }

    // On edit, the divide body seeds every field from the saved expense so it re-renders the exact split.
    val divide = rememberSaveable(saver = ReceiptDivideSaver) { DivideSplitState(prefill, rememberedSplit.takeIf { prefill == null }) }
    val itemized = rememberSaveable(saver = ReceiptItemizedSaver) { ItemizedBillState() }
    var byItems by rememberSaveable { mutableStateOf(false) }
    // A scan only picks the split while nobody has tapped a tile (an edit already has its split).
    var modeTapped by rememberSaveable { mutableStateOf(editing) }
    // A saved By share or Exact split keeps a fourth tile of its own; new expenses can't pick those.
    val legacyMode = prefill?.mode?.takeIf { it == SplitMode.Share || it == SplitMode.Exact }
    // What the old receipt filled, so Replace clears only the values still owned by the scan.
    var titleFromScan by rememberSaveable { mutableStateOf<String?>(null) }
    var amountFromScan by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingItems by remember { mutableStateOf<EditBillState?>(null) }
    val checking = itemCheck != null && !itemCheck.done
    // Save tapped while the full read is still running.
    var saveWhenChecked by remember { mutableStateOf<BillNext?>(null) }
    // The last quick read, kept after the route hands its pages to the item scan, for the receipt row.
    var lastRead by remember { mutableStateOf<ReceiptSummary?>(null) }
    fun clearWhatTheOldReceiptFilled() {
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
                if (receiptRead is ReceiptReadUi.Read && scanned == null) onItemizeReceipt()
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

    fun currentItems() = EditBillState(title, itemized.items, itemized.taxText, itemized.gratuityText,
        itemized.otherChargesText, itemized.tipText, itemized.discountText, !itemized.showUnverifiedNotice)

    val hasItems = currentItems().hasReceiptDraftEntries()
    SideEffect { onHasItems(hasItems) }

    fun mergeItems(incoming: EditBillState, mode: ScanMergeMode) {
        itemized.applyScan(mergeReceiptScan(currentItems(), incoming, mode).state)
        pendingItems = null
    }

    // The route delivers one combined handoff, after both requests have finished or manual entry wins.
    // Consume the id before writing the snapshot so recomposition cannot apply a second reply.
    LaunchedEffect(receiptHandoff?.readId) {
        val result = receiptHandoff ?: return@LaunchedEffect
        val applied = Snapshot.withMutableSnapshot {
            if (!onConsumeHandoff(result.readId)) return@withMutableSnapshot false
            saveWhenChecked = null
            if (result.replacing) clearWhatTheOldReceiptFilled()
            result.quick?.let { read ->
                lastRead = read.summary
                val fill = receiptFill(read.summary, read.suggestedTitle, title, divide.amountSubunits,
                    currencyPicked = currencyPicked || itemized.items.any { !it.isUntouched() }, amountEmpty = divide.amountText.isBlank())
                fill.title?.let { title = it; titleFromScan = it }
                fill.amountText?.let { divide.amountText = it; amountFromScan = it }
                fill.currency?.let { currency = it }
                if (!datePicked) trustedReceiptDate(read.summary.printedDate, today)?.let { expenseDate = it }
                if (!categoryPicked) categoryId = guessCategory(title, categoryHistory, read.summary.categoryKey, categories)
            }
            result.draft?.let { draft ->
                if (title.isBlank() && draft.title.isNotBlank()) {
                    title = draft.title
                    titleFromScan = title
                }
                if (!datePicked && result.quick?.summary?.printedDate == null) draft.receiptDate?.let { expenseDate = it }
                if (divide.amountText.isBlank() && draft.detectedTotalSubunits > 0) {
                    divide.amountText = format2dp(draft.detectedTotalSubunits / 100.0)
                    amountFromScan = divide.amountText
                    if (!currencyPicked && itemized.items.all { it.isUntouched() }) draft.receiptCurrency?.let { currency = it }
                }
                if (!modeTapped && draft.items.count { it.label.isNotBlank() } >= 2) byItems = true
                if (currentItems().hasReceiptDraftEntries()) {
                    if (byItems) pendingItems = draft
                } else {
                    itemized.applyScan(draft, unchecked = result.unchecked)
                }
                if (!categoryPicked && result.quick == null) categoryId = draft.categoryKey
            }
            true
        }
        if (!applied) return@LaunchedEffect
        scope.launch {
            scrollState.scrollTo(0)
            if (result.manual) {
                androidx.compose.runtime.withFrameNanos { }
                when {
                    title.isBlank() -> titleFocus.requestFocus()
                    !byItems && divide.amountText.isBlank() -> amountFocus.requestFocus()
                    else -> Unit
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
    val payerDisplayName = if (payer == null || payer.isMe) "You" else payer.name
    // Auto-select members that appear after a placeholder is added, without re-selecting ones the user deselected.
    LaunchedEffect(participants) {
        val fresh = participants.map { it.userId }.toSet() - known
        if (fresh.isNotEmpty()) {
            if (!editing) selected = selected + fresh
            known = known + fresh
        }
    }

    val selectedList = participants.filter { it.userId in selected }
    val ids = selectedList.map { it.userId }
    LaunchedEffect(divide.splitLabel, selected, ids) { divide.seed(ids, selected) }

    val isItemized = byItems
    val shownCurrency = currency
    val shownSymbol = currencySymbol(shownCurrency)
    // A restaurant bill is always "Food & Drink" — no point asking, so the Category field is hidden
    // for this path and the category is set for the user.
    LaunchedEffect(isItemized, scanned, locked) { if (!locked && isItemized && !categoryPicked) categoryId = scanned?.categoryKey ?: "food" }

    // The category picks itself from the title (and the receipt read) until someone chooses one.
    val receiptCategory = (receiptRead as? ReceiptReadUi.Read)?.summary?.categoryKey
    LaunchedEffect(title, receiptCategory, categories, isItemized, locked) {
        if (!locked && !categoryPicked && !isItemized) categoryId = guessCategory(title, categoryHistory, receiptCategory, categories)
    }

    val divideValid = divide.amountSubunits > 0 && title.isNotBlank() && selected.isNotEmpty() && divide.splitValid(ids)
    val itemizedValid = title.isNotBlank() && selected.isNotEmpty() && itemized.hasItem && !itemized.unnamedPrice && itemized.totalProblem == null
    val isValid = if (isItemized) itemizedValid else divideValid

    val itemError = remember { BringIntoViewRequester() }
    var itemErrorReveal by remember { mutableIntStateOf(0) }
    LaunchedEffect(itemErrorReveal) {
        if (itemErrorReveal > 0) itemError.bringIntoView()
    }

    val scanNotice = remember { BringIntoViewRequester() }

    // The Save action, shared by the top bar and the button under the totals (A4). Stays live so we can
    // validate on tap and reveal the gaps instead of leaving a dead, greyed button.
    val submit = fun(next: BillNext) {
        if (!isValid) {
            showErrors = true
            if (!isItemized || title.isBlank() || selected.isEmpty()) {
                // Only the split is wrong: its "10% left to assign" line is at the bottom, not the top.
                val splitOnly = !isItemized && title.isNotBlank() && divide.amountSubunits > 0 && selected.isNotEmpty()
                focusManager.clearFocus()
                scope.launch { scrollState.animateScrollTo(if (splitOnly) scrollState.maxValue else 0) }
            } else {
                itemErrorReveal++
            }
            return
        }
        if (isItemized && checking) {
            focusManager.clearFocus()
            saveWhenChecked = next
            return
        }
        if (isItemized) {
            onSaveItemized(itemized.submit(title.trim(), selected, effectivePayerId, expenseDate, next).copy(currency = currency))
        } else {
            onSave(divide.submit(title.trim(), effectivePayerId, currency, categoryId, ids, expenseDate))
        }
    }

    // The full read lands on top of the first draft. A waiting Save goes ahead only if no amount moved.
    var confirmDiscard by remember { mutableStateOf(false) }
    val latestSubmit by rememberUpdatedState(submit)
    LaunchedEffect(itemCheck?.readId, itemCheck?.done) {
        val check = itemCheck?.takeIf { it.done } ?: return@LaunchedEffect
        val next = saveWhenChecked
        val sure = Snapshot.withMutableSnapshot {
            if (!onConsumeCheck(check.readId)) return@withMutableSnapshot false
            saveWhenChecked = null
            val settled = settleScan(check.first, currentItems(), check.final)
            itemized.applyScan(settled.state, corrected = settled.corrected)
            val printed = check.final?.detectedTotalSubunits ?: 0L
            if (printed > 0 && divide.amountText == amountFromScan && divide.amountSubunits == check.first.detectedTotalSubunits) {
                divide.amountText = format2dp(printed / 100.0)
                amountFromScan = divide.amountText
            }
            settled.state.verified && settled.corrected.isEmpty()
        }
        if (next == null || confirmDiscard || !byItems || locked) return@LaunchedEffect
        // Not in this effect: consuming the check changes its key, which would cancel it at the first suspension.
        scope.launch {
            // Submit and the notice both need the frame that has the settled items in it.
            androidx.compose.runtime.withFrameNanos { }
            if (sure) latestSubmit(next) else scanNotice.bringIntoView()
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
            itemized.items.map { Triple(it.label, it.quantity, it.totalText) },
            listOf(itemized.taxText, itemized.gratuityText, itemized.otherChargesText, itemized.tipText, itemized.discountText),
        )
    val baseline = remember { entered }
    val unsaved = entered != baseline && !saving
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
        if (rowReceipts.isEmpty() || receiptRead !is ReceiptReadUi.Read) lastRead = null
    }
    val receiptText =
        receiptRowText(
            remote = rowReceipts.firstOrNull()?.remoteUrl != null,
            read = receiptRead,
            merchant = lastRead?.merchantName ?: scanned?.merchantName,
            printedDate = lastRead?.printedDate?.let { trustedReceiptDate(it, today) } ?: scanned?.receiptDate,
            printedTime = lastRead?.printedTime ?: scanned?.printedTime,
            itemsLine = if (isItemized && scanned != null && itemized.hasItem) itemsLine(itemized, shownCurrency) else null,
        ).let { if (receiptUnread) it.copy(caption = "Not read by AI") else it }

    // "Add anyway" hides the card for that match only; a different match (a new receipt) shows again.
    var dismissedDuplicate by remember { mutableStateOf<String?>(null) }
    val duplicate =
        receiptFingerprint(
            lastRead ?: (receiptRead as? ReceiptReadUi.Read)?.summary,
            scanned,
            today,
        )?.takeIf { !editing && rowReceipts.isNotEmpty() }
            ?.let { findLikelyDuplicate(it, duplicateCandidates, today, currencyCode) }
            ?.takeIf { it.expenseId != dismissedDuplicate }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().receiptEditorAccessibility(locked).background(c.page).systemBarsPadding()) {
            EvTopBar(
                title = if (editing) "Edit expense" else "New expense",
                navIcon = { EvIconButton(if (editing) EvIcons.Close else EvIcons.Back, leave) },
                actions = { TopBarSaveButton(saving || (saveWhenChecked != null && isItemized)) { submit(BillNext.Choose) } },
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
                        readsWithAi = readsWithAi,
                        onRead = if (receiptUnread) ({ onReadReceipt(isItemized) }) else null,
                        // In By items a receipt is read line by line straight away; otherwise the quick read decides.
                        onSource = { source ->
                            if (isItemized) {
                                onScanReceipt(source)
                            } else {
                                onPickReceipt(source)
                            }
                        },
                        onAddMore = openReceipt,
                        unreadable = receiptUnreadable,
                        onRemoveReceipt = onRemoveReceipt,
                        onRemoveAttachedReceipt = onRemoveAttachedReceipt,
                        onOpen = { viewerIndex = it },
                        // Same source choice as attaching; a pick swaps the receipt and reads it again, and a
                        // cancelled picker leaves the old one exactly as it was.
                        onReplace = {
                            if (isItemized) openScan() else openReceipt()
                        },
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
                        { title = it; titleFromScan = null },
                        placeholder = "What was it for?",
                        isError = showErrors && title.isBlank(),
                        modifier = Modifier.focusRequester(titleFocus),
                    )
                }
                if (showErrors && title.isBlank()) Text("Give it a title", color = c.danger, fontSize = 13.5.sp)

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
                            onAmount = { divide.amountText = it; amountFromScan = null },
                            symbol = shownSymbol,
                            currency = shownCurrency,
                            onCurrencyClick = { showCurrencyDialog = true },
                            isError = showErrors && divide.amountSubunits <= 0,
                            focusRequester = amountFocus,
                        )
                        if (showErrors && divide.amountSubunits <= 0) Text("Enter an amount", color = c.danger, fontSize = 13.5.sp)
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
                            checking = checking,
                            savesWhenChecked = saveWhenChecked != null,
                            noticeModifier = Modifier.bringIntoViewRequester(scanNotice),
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
            visible = !overlayOpen && !locked,
        )
        val announced = readingCard?.let { card ->
            if (card.phase != ReceiptReadPhase.Success) card else {
                val fields = buildList {
                    if ((title.isBlank() || titleFromScan != null) && (card.found?.merchantName != null || card.draft?.title?.isNotBlank() == true)) add("title")
                    if ((divide.amountText.isBlank() || amountFromScan != null) && (card.found?.totalSubunits ?: card.draft?.detectedTotalSubunits ?: 0) > 0) add("amount")
                    if (!datePicked && (trustedReceiptDate(card.found?.printedDate, today) != null || card.draft?.receiptDate != null)) add("date")
                }
                val names = when (fields.size) {
                    0 -> null
                    1 -> fields.single()
                    else -> fields.dropLast(1).joinToString(", ") + " and " + fields.last()
                }
                card.copy(successAnnouncement = names?.let { "Receipt read. Filled $it" })
            }
        }
        ReceiptReadingCard(announced, onReadFirstFrame, onCancelScan, onDismissScan, onRetryScan,
            onPick = if (isItemized) onScanReceipt else onPickReceipt)
        if (pendingItems != null && !locked) {
            val incoming = pendingItems!!
            EvModalScaffold(onDismiss = { mergeItems(incoming, ScanMergeMode.ADD) }) {
                Text("Found ${incoming.items.count { it.isComplete() }} items", color = c.ink, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text("This expense already has items.", color = c.ink2, modifier = Modifier.padding(vertical = 12.dp))
                EvButton("Add to current items", { mergeItems(incoming, ScanMergeMode.ADD) })
                EvButton("Replace all items", { mergeItems(incoming, ScanMergeMode.REPLACE) }, variant = ButtonVariant.Secondary)
            }
        }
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
            people = participants.map { PickerPersonUi(it.userId, it.name, it.isMe) },
            selected = selected,
            onPick = { id, include ->
                selected = if (include) selected + id else selected - id
                known = known + id
            },
            onAdd = onAddPlaceholder,
            onDismiss = { showAddDialog = false },
        )
    }

    if (showReceiptSource) {
        ScanSourceSheet(title = "Add a receipt", onScan = onPickReceipt, onDismiss = { showReceiptSource = false })
    }

    if (showCurrencyDialog) {
        CurrencySheet(currency = currency, onPick = { currency = it; currencyPicked = true }, onDismiss = { showCurrencyDialog = false })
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
            onAddSomeoneNew = onAddPlaceholder,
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
            onScan = onScanReceipt,
            title = if (readsWithAi) "Scan the bill" else "Add a receipt",
            onDismiss = { showScanSource = false },
        )
    }
    discardDialog()
}
