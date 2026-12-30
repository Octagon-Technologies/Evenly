package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.ReceiptId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.localIsoDate
import app.splitevenly.core.time.localNoonEpochMillis
import app.splitevenly.core.time.localToday
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.core.time.shortDate
import app.splitevenly.data.upload.ReceiptUploadManager
import app.splitevenly.domain.activity.HistoryEventType
import app.splitevenly.domain.activity.ReceiptUploadStatus
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.expense.BillExtrasInput
import app.splitevenly.domain.expense.CategoryDefaults
import app.splitevenly.domain.expense.EditExpense
import app.splitevenly.domain.expense.NewBill
import app.splitevenly.domain.expense.NewBillItem
import app.splitevenly.domain.expense.NewExpense
import app.splitevenly.domain.expense.NewShare
import app.splitevenly.domain.expense.SPLIT_MODE_ITEMIZED
import app.splitevenly.domain.expense.TipSplitMode
import app.splitevenly.domain.expense.expenseDateChipLabel
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.receipt.ReceiptOcr
import app.splitevenly.domain.repository.ActivityRepository
import app.splitevenly.domain.repository.BillRepository
import app.splitevenly.domain.repository.CategoryRepository
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.platform.AiReceiptConsent
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.EvAnalytics
import app.splitevenly.platform.FilePicker
import app.splitevenly.platform.PdfRasterizer
import app.splitevenly.platform.PickKind
import app.splitevenly.platform.PickSource
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.screen.bill.BillNext
import app.splitevenly.ui.screen.bill.priceToSubunits
import app.splitevenly.ui.screen.bill.scanEditStats
import app.splitevenly.ui.screen.expense.AddExpensePrefill
import app.splitevenly.ui.screen.expense.AddExpenseScreen
import app.splitevenly.ui.screen.expense.AddParticipantUi
import app.splitevenly.ui.screen.expense.DELETE_BILL_BODY
import app.splitevenly.ui.screen.expense.DELETE_QUICK_SPLIT_BODY
import app.splitevenly.ui.screen.expense.DetailShareUi
import app.splitevenly.ui.screen.expense.ExpenseDetailScreen
import app.splitevenly.ui.screen.expense.ExpenseDetailState
import app.splitevenly.ui.screen.expense.HandleAskUi
import app.splitevenly.ui.screen.expense.HistoryUi
import app.splitevenly.ui.screen.expense.PaymentsInTheWaySheet
import app.splitevenly.ui.screen.expense.PaymentsInTheWayUi
import app.splitevenly.ui.screen.expense.ReceiptUi
import app.splitevenly.ui.screen.expense.ReceiptUploadUi
import app.splitevenly.ui.screen.expense.SplitApproach
import app.splitevenly.ui.screen.expense.SplitMode
import app.splitevenly.ui.screen.expense.format2dp
import app.splitevenly.ui.screen.expense.formatPercent
import app.splitevenly.ui.screen.expense.handleAskFor
import app.splitevenly.ui.screen.expense.rememberedSplitOf
import app.splitevenly.ui.screen.expense.startingParticipants
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/**
 * Add expense, wired. One screen, two split approaches: "Divide the total" persists a normal expense with
 * the split the editor computed; "By what each had" runs the scan pipeline and creates an itemized bill,
 * then hands off to its live claim screen ([onCreatedBill]). The review screen's two buttons say where:
 * [BillNext.Choose] is the editor's own save, which still goes through the chooser.
 */
@OptIn(ExperimentalTime::class)
@Composable
fun AddExpenseRoute(
    groupId: String,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    onCreatedBill: (String, BillNext) -> Unit,
    onOpenExpense: (groupId: String, expenseId: String) -> Unit = { _, _ -> },
) {
    val expenses = koinInject<ExpenseRepository>()
    val bills = koinInject<BillRepository>()
    val groups = koinInject<GroupRepository>()
    val categoriesRepo = koinInject<CategoryRepository>()
    val auth = koinInject<AuthSession>()
    val filePicker = koinInject<FilePicker>()
    val cameraGate = rememberCameraPermissionGate()
    val ocr = koinInject<ReceiptOcr>()
    // Resilient upload pipeline (D-22). Bound only when Supabase is configured; null on the offline build —
    // and when it's null we hide the receipt strip entirely rather than offer an attach that goes nowhere.
    val koin = getKoin()
    val uploadManager = remember { koin.getOrNull<ReceiptUploadManager>() }
    val stagedPdf = rememberStagedPdfRenderers(uploadManager)
    val analytics = remember { koin.getOrNull<EvAnalytics>() }
    val aiConsent = koinInject<AiReceiptConsent>()
    val aiGate = rememberAiReceiptGate(aiConsent)
    val aiChoice by aiConsent.choice.collectAsStateWithLifecycle()
    LaunchedEffect(aiConsent) { aiConsent.load() }
    val quickRead = rememberReceiptQuickRead(ocr, groupId, uploadManager, analytics, aiConsent)
    val gid = remember(groupId) { GroupId(groupId) }
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val categories by remember(gid) { categoriesRepo.observeCategories(gid) }.collectAsStateWithLifecycle(CategoryDefaults.all)
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scanned = quickRead.scanned
    val recentExpenses by remember(gid) { expenses.observeExpensesWithShares(gid) }.collectAsStateWithLifecycle(null)
    // Wait for the group's history to load before rendering — same "gate on first load" convention as
    // BillEditRoute/EditExpenseRoute — so the default participant set is computed exactly once, correctly.
    if (recentExpenses == null) return

    val participants =
        members
            .map { AddParticipantUi(it.userId.value, capitalizeName(it.displayName ?: "Someone"), it.userId == userId) }
            .ifEmpty { listOfNotNull(userId?.let { AddParticipantUi(it.value, "You", true) }) }
    // A new expense starts in the currency of the group's newest one, so a run of KES spending on a trip stays KES
    // without re-picking it each time; a group with no expenses starts in its own currency.
    val currency = recentExpenses?.maxByOrNull { it.expense.createdAt }?.expense?.currency ?: group?.baseCurrency ?: "USD"
    val duplicateCandidates = rememberDuplicateCandidates(gid, userId, expenses, groups)
    val startingParticipantIds = remember(members, recentExpenses, userId) { startingParticipants(members, recentExpenses.orEmpty(), userId) }

    val pickReceipt = aiGate.wrap(cameraGate.wrap { source ->
        analytics?.capture(
            AnalyticsEvents.SCAN_SOURCE_CHOSEN,
            mapOf("source" to source.name.lowercase(), "group_id" to gid.value),
        )
        if (!saving) scope.launch {
            val picked = filePicker.pick(source, PickKind.ImageOrPdf)
            quickRead.start((picked as? AppResult.Ok)?.value.orEmpty(), source, itemsOnly = false)
        }
    })
    val pickItems = aiGate.wrap(cameraGate.wrap { source ->
        analytics?.capture(
            AnalyticsEvents.SCAN_SOURCE_CHOSEN,
            mapOf("source" to source.name.lowercase(), "group_id" to gid.value),
        )
        if (!saving) scope.launch {
            val picked = filePicker.pick(source, PickKind.ImageOrPdf)
            quickRead.start((picked as? AppResult.Ok)?.value.orEmpty(), source, itemsOnly = true)
        }
    })

    AddExpenseScreen(
        participants = participants,
        categories = categories,
        currencyCode = currency,
        saving = saving,
        startingParticipantIds = startingParticipantIds,
        rememberedSplit = remember(recentExpenses) { rememberedSplitOf(recentExpenses?.firstOrNull()) },
        receipts = quickRead.receipts.map { it.toUi() },
        receiptsEnabled = uploadManager != null,
        receiptRead = quickRead.read,
        categoryHistory = remember(recentExpenses) { categoryHistoryOf(recentExpenses) },
        readingCard = quickRead.card,
        receiptHandoff = quickRead.handoff,
        onConsumeHandoff = quickRead::consumeHandoff,
        itemCheck = quickRead.check,
        onConsumeCheck = quickRead::consumeCheck,
        onHasItems = { quickRead.editorHasItems = it },
        onReadFirstFrame = quickRead::firstFrame,
        receiptUnreadable = quickRead.unreadable,
        scanned = scanned,
        notice = notice,
        onDismissNotice = { notice = null },
        loadPdfPageCount = stagedPdf.pageCount,
        renderPdfPage = stagedPdf.renderPage,
        onBack = onBack,
        onScanReceipt = pickItems,
        onCancelScan = quickRead::cancel,
        onRetryScan = quickRead::retry,
        onDismissScan = quickRead::manual,
        onSplitApproachChosen = { approach ->
            analytics?.capture(
                AnalyticsEvents.SPLIT_APPROACH_CHOSEN,
                mapOf("approach" to if (approach == SplitApproach.ByItem) "by_item" else "divide"),
            )
        },
        onAddPlaceholder = { name -> (groups.addPlaceholder(gid, name, createdBy = userId) as? AppResult.Ok)?.value?.userId?.value },
        duplicateCandidates = duplicateCandidates,
        onOpenExpense = onOpenExpense,
        onPickReceipt = pickReceipt,
        onItemizeReceipt = quickRead::itemizeAttached,
        readsWithAi = aiChoice != false,
        receiptUnread = quickRead.unread,
        onReadReceipt = { itemsOnly -> aiGate.readAttached { quickRead.readAttached(itemsOnly) } },
        onRemoveReceipt = { i ->
            quickRead.removed()
            quickRead.receipts.getOrNull(i)?.let { dropped ->
                quickRead.receipts = quickRead.receipts - dropped
                uploadManager?.discardStagedDetached(listOf(dropped))
            }
            null
        },
        onSave = { submit ->
            val me = userId
            if (!saving && me != null && submit.shares.isNotEmpty()) {
                saving = true
                scope.launch {
                    val shares =
                        submit.shares.map { s ->
                            NewShare(
                                userId = UserId(s.userId),
                                owedSubunits = s.owedSubunits,
                                shareUnits = s.units,
                                sharePercentage = s.percent,
                                shareExactSubunits = s.exactSubunits,
                            )
                        }
                    val input =
                        NewExpense(
                            groupId = gid,
                            title = submit.title,
                            amountSubunits = submit.amountSubunits,
                            currency = submit.currency,
                            expenseDate = submit.expenseDate,
                            payerUserId = UserId(submit.payerUserId),
                            splitMode = submit.mode.wire,
                            createdBy = me,
                            shares = shares,
                            categoryId = submit.categoryId,
                            // `scanned` is set once a scan draft is loaded and never cleared afterward
                            // in this composable, so it stays the record of how the items got here even
                            // if the user went on to edit them by hand.
                            fromScan = scanned != null,
                        )
                    when (val result = expenses.addExpense(input)) {
                        is AppResult.Ok -> {
                            // Bytes are already on disk; this only records them. billReceipts rides along: scanning
                            // and then switching to Divide must not throw away the receipt already photographed.
                            quickRead.attachedIds = quickRead.receipts.mapTo(HashSet()) { it.id }
                            uploadManager?.attach(result.value.id, gid, quickRead.receipts)
                            AfterSaveAskRequest.pending.value =
                                handleAskFor(
                                    meUserId = me.value,
                                    payerUserId = submit.payerUserId,
                                    title = submit.title,
                                    currency = submit.currency,
                                    shares = submit.shares.map { it.userId to it.owedSubunits },
                                    nameOf = { id -> members.firstOrNull { it.userId.value == id }?.displayName },
                                    hasApp = { id -> members.firstOrNull { it.userId.value == id }?.isPlaceholder != true },
                                )
                            onSaved()
                        }

                        is AppResult.Err -> {
                            saving = false
                        }
                    }
                }
            }
        },
        onSaveItemized = { submit ->
            val me = userId ?: return@AddExpenseScreen
            if (saving) return@AddExpenseScreen
            saving = true
            notice = null
            scope.launch {
                val extras =
                    BillExtrasInput(
                        taxSubunits = submit.taxSubunits,
                        gratuitySubunits = submit.gratuitySubunits,
                        tipSubunits = submit.tipSubunits,
                        tipSplitMode = TipSplitMode.EVEN, // tip is firmly an even split
                        discountSubunits = submit.discountSubunits,
                        otherChargesSubunits = submit.otherChargesSubunits,
                    )
                val result =
                    bills.createBill(
                        NewBill(
                            groupId = gid,
                            title = submit.title,
                            currency = submit.currency ?: currency,
                            expenseDate = submit.expenseDate ?: Clock.System.localToday(),
                            // The shared header's "Paid by" carries over; fall back to me if it's blank.
                            payerUserId = submit.payerUserId?.takeIf { it.isNotBlank() }?.let { UserId(it) } ?: me,
                            createdBy = me,
                            items = submit.items.map { NewBillItem(it.label.trim(), it.quantity, priceToSubunits(it.totalText)) },
                            extras = extras,
                            participantUserIds = submit.participantIds.map { UserId(it) },
                        ),
                    )
                when (result) {
                    is AppResult.Ok -> {
                        // The scanned pages ride along as the bill's receipt (background upload).
                        quickRead.attachedIds = quickRead.receipts.mapTo(HashSet()) { it.id }
                        uploadManager?.attach(result.value, gid, quickRead.receipts)
                        // The trust metric: how much of the OCR draft survived to what actually got saved.
                        scanned?.let { s ->
                            val (changed, total) = scanEditStats(s.items, submit.items)
                            analytics?.capture(
                                AnalyticsEvents.SCAN_RESULT_EDITED,
                                mapOf("items_changed" to changed, "items_total" to total, "group_id" to gid.value),
                            )
                        }
                        AfterSaveAskRequest.pending.value =
                            HandleAskUi(submit.title.trim().ifEmpty { "Expense" }, submit.currency ?: currency)
                        onCreatedBill(result.value.value, submit.next)
                    }

                    is AppResult.Err -> {
                        saving = false
                        notice = "Couldn't save the bill. Nothing was lost, so tap Save & continue to try again."
                    }
                }
            }
        },
    )

    // Last, so the gate lands over the screen rather than under it.
    CameraPermissionGateHost(cameraGate)
    AiReceiptGateHost(aiGate)
}

/** Edit expense, wired: prefills the split editor from the saved expense; Save replaces its shares. */
@OptIn(ExperimentalTime::class)
@Composable
fun EditExpenseRoute(
    groupId: String,
    expenseId: String,
    onBack: () -> Unit,
    onSaved: () -> Unit,
) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val categoriesRepo = koinInject<CategoryRepository>()
    val auth = koinInject<AuthSession>()
    val eid = remember(expenseId) { ExpenseId(expenseId) }
    val gid = remember(groupId) { GroupId(groupId) }
    val detail by remember(eid) { expenses.observeExpense(eid) }.collectAsStateWithLifecycle(null)
    val categories by remember(gid) { categoriesRepo.observeCategories(gid) }.collectAsStateWithLifecycle(CategoryDefaults.all)
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val settlements = koinInject<SettlementRepository>()
    // An edit that needs payments removed first, held while its sheet is open.
    var held by remember { mutableStateOf<Pair<EditExpense, PaymentsInTheWayUi>?>(null) }
    val cameraGate = rememberCameraPermissionGate()
    val receipts = rememberEditExpenseReceipts(eid, gid)

    val loaded = detail
    if (loaded == null) {
        ExpenseDetailScreen(state = ExpenseDetailState.Loading, onBack = onBack)
        return
    }
    val ews = remember(eid) { loaded }
    val e = ews.expense
    val currency = e.currency
    // Active members are available to add. Original participants and the payer remain
    // selectable even if they left or the active membership query has not finished.
    val formerNames by remember(gid) { groups.observeFormerNames(gid) }.collectAsStateWithLifecycle(emptyMap())
    val historical = ews.shares.map { it.userId } + listOfNotNull(e.payerUserId)
    val participants =
        (members.map { AddParticipantUi(it.userId.value, capitalizeName(it.displayName ?: "Someone"), it.userId == userId) } +
            historical.mapIndexed { index, id ->
                val label = formerNames[id.value]?.let { capitalizeName(it) } ?: "Original member ${index + 1}"
                AddParticipantUi(id.value, label, id == userId)
            }).distinctBy { it.userId }

    val prefill =
        remember(ews) {
            AddExpensePrefill(
                amountSubunits = e.amountSubunits,
                title = e.realTitle,
                payerUserId = e.payerUserId?.value ?: "",
                selectedUserIds = ews.shares.map { it.userId.value }.toSet(),
                mode = SplitMode.fromWire(e.splitMode),
                shareUnits = ews.shares.mapNotNull { s -> s.shareUnits?.let { s.userId.value to it } }.toMap(),
                percentText = ews.shares.mapNotNull { s -> s.sharePercentage?.let { s.userId.value to formatPercent(it) } }.toMap(),
                exactText = ews.shares.mapNotNull { s -> s.shareExactSubunits?.let { s.userId.value to format2dp(it / 100.0) } }.toMap(),
                categoryId = e.categoryId,
                expenseDate = e.expenseDate,
            )
        }

    suspend fun save(input: EditExpense) {
        when (val saved = expenses.editExpense(eid, input)) {
            is AppResult.Ok -> {
                receipts.attachOnSave()
                onSaved()
            }

            is AppResult.Err -> {
                val fields = (saved.error as? AppError.Validation)?.fieldErrors.orEmpty()
                val blocked =
                    if ("currency" !in fields && "payer" !in fields) {
                        null
                    } else {
                        paymentsInTheWay(
                            settlements,
                            eid,
                            newPayer = input.payerUserId?.takeIf { it != e.payerUserId },
                            newCurrency = input.currency,
                            viewer = userId,
                            nameOf = { id -> participants.firstOrNull { it.userId == id.value }?.name ?: "Someone" },
                        )
                    }
                saving = false
                if (blocked != null) {
                    held = input to blocked
                } else {
                    notice =
                        if ("stale" in fields) {
                            "This expense changed. Reopen it to review the latest split."
                        } else {
                            "Couldn't save this expense. Check the amounts and try again."
                        }
                }
            }
        }
    }

    AddExpenseScreen(
        editing = true,
        participants = participants,
        categories = categories,
        currencyCode = currency,
        saving = saving,
        notice = notice,
        onDismissNotice = { notice = null },
        prefill = prefill,
        receipts = receipts.ui,
        receiptsEnabled = receipts.enabled,
        onPickReceipt = cameraGate.wrap(receipts.pick),
        onRemoveReceipt = receipts.remove,
        loadPdfPageCount = receipts.loadPdfPageCount,
        renderPdfPage = receipts.renderPdfPage,
        onBack = onBack,
        onAddPlaceholder = { name -> (groups.addPlaceholder(gid, name, createdBy = userId) as? AppResult.Ok)?.value?.userId?.value },
        onSave = { submit ->
            if (submit.shares.isNotEmpty()) {
                saving = true
                scope.launch {
                    val shares =
                        submit.shares.map { s ->
                            NewShare(
                                userId = UserId(s.userId),
                                owedSubunits = s.owedSubunits,
                                shareUnits = s.units,
                                sharePercentage = s.percent,
                                shareExactSubunits = s.exactSubunits,
                            )
                        }
                    val input =
                        EditExpense(
                            opened = ews,
                            title = submit.title,
                            amountSubunits = submit.amountSubunits,
                            currency = submit.currency,
                            expenseDate = submit.expenseDate,
                            payerUserId = UserId(submit.payerUserId),
                            splitMode = submit.mode.wire,
                            shares = shares,
                            notes = e.notes,
                            categoryId = submit.categoryId,
                            editedBy = userId,
                        )
                    save(input)
                }
            }
        },
    )
    held?.let { (input, blocked) ->
        PaymentsInTheWaySheet(
            blocked,
            onConfirm = {
                held = null
                saving = true
                scope.launch { save(input.copy(removePayments = blocked.ids.mapTo(HashSet()) { SettlementId(it) })) }
            },
            onDismiss = { held = null },
        )
    }
    CameraPermissionGateHost(cameraGate)
}

/**
 * Expense detail, wired: streams the expense + its shares into the read-only detail screen, plus the
 * F5 activity layer — comment thread, saved receipts, and the history feed.
 */
@OptIn(ExperimentalTime::class)
@Composable
fun ExpenseDetailRoute(
    groupId: String,
    expenseId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit = {},
    // Where "Pick your items" / "Change picks" goes for an ITEMIZED bill: the assign screen (Route.ClaimBill).
    onOpenClaim: (String?) -> Unit = {},
    // The bill's QR / share-link sheet (Route.ShareBillLink); a quick split's even bill offers it too.
    onShareItems: () -> Unit = {},
    // The itemized bill's menu/items/extras editor (Route.SplitBill), surfaced as the top-bar "Edit".
    onEditBill: () -> Unit = {},
    onDeleting: () -> Unit = {},
    onDeleted: () -> Unit = {},
    onOpenGroupSettings: () -> Unit = {},
) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val settlements = koinInject<SettlementRepository>()
    val auth = koinInject<AuthSession>()
    val activity = koinInject<ActivityRepository>()
    // Resilient upload pipeline (D-22). Bound only when Supabase is configured; null on the offline build.
    val koin = getKoin()
    val uploadManager = remember { koin.getOrNull<ReceiptUploadManager>() }
    // In-app receipt viewer plumbing: PDFs are downloaded once + rasterized natively (no external browser).
    val http = koinInject<HttpClient>()
    val rasterizer = remember { PdfRasterizer() }
    val pdfBytes = remember { mutableMapOf<String, ByteArray>() }
    val pdfBytesLock = remember { Mutex() }
    val getPdfBytes: suspend (String) -> ByteArray? = { url ->
        pdfBytesLock.withLock {
            pdfBytes[url] ?: runCatching { http.get(url).readRawBytes() }.getOrNull()?.also { pdfBytes[url] = it }
        }
    }
    val eid = remember(expenseId) { ExpenseId(expenseId) }
    val gid = remember(groupId) { GroupId(groupId) }
    val detail by remember(eid) { expenses.observeExpense(eid) }.collectAsStateWithLifecycle(null)
    // Track F one-sided nudge: this device's split edit was superseded while it was behind.
    val supersededNotice by remember(eid) { expenses.observeSupersededNotice(eid) }.collectAsStateWithLifecycle(false)
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val payments by remember(eid) { settlements.observeExpensePayments(eid) }.collectAsStateWithLifecycle(emptyList())
    val receipts by remember(eid) { activity.observeReceipts(eid) }.collectAsStateWithLifecycle(emptyList())
    val history by remember(eid) { activity.observeHistory(eid) }.collectAsStateWithLifecycle(emptyList())
    val pendingUploads by remember(eid) {
        uploadManager?.observe(eid) ?: flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val proofs = rememberPaymentProofs(gid, userId)
    // The method last used on this device, pre-picked next time. Device-local: it's a convenience, and a
    // wrong guess costs one tap.
    val storage = koinInject<SecureStorage>()
    var lastMethod by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { lastMethod = storage.getString(LAST_PAYMENT_METHOD_KEY) }
    val today = remember { Clock.System.localToday() }

    val ews = detail
    if (ews == null) {
        ExpenseDetailScreen(state = ExpenseDetailState.Loading, onBack = onBack)
        return
    }
    val e = ews.expense
    val nameByUser = members.associate { it.userId.value to capitalizeName(it.displayName ?: "Someone") }

    fun nameOf(id: UserId?): String =
        when {
            id == null -> "Someone"
            id == userId -> "You"
            else -> nameByUser[id.value] ?: "Someone"
        }
    // An itemized bill's shares only cover what's been claimed *so far*; the rest of the bill total isn't
    // yet anyone's. Surface that gap as an explicit "Unclaimed" row so the split still sums to the total —
    // e.g. of 5 diners, if only Andrew + Bob have claimed, the detail shows Unclaimed, Andrew, then Bob.
    val isItemized = e.splitMode == SPLIT_MODE_ITEMIZED
    val quickSplit = remember(groupId) { groups.observeGroup(GroupId(groupId)) }.collectAsStateWithLifecycle(null).value?.isQuick == true
    val billPick = rememberBillPick(eid, isItemized, userId)
    val unclaimedSubunits = if (isItemized) (e.amountSubunits - ews.shares.sumOf { it.owedSubunits }).coerceAtLeast(0L) else 0L
    val paymentUi = payments.map { p -> proofs.decorate(paymentUi(p.record, userId, p.appliedHereSubunits, p.billCount) { nameOf(it) }) }
    val rows =
        ews.shares.map { s ->
            DetailShareUi(
                name = nameOf(s.userId),
                owedSubunits = s.owedSubunits,
                paidSubunits = s.owedSubunits - s.remainingSubunits,
                remainingSubunits = s.remainingSubunits,
                coveredSubunits = s.coveredSubunits,
                me = s.userId == userId,
                payer = s.userId == e.payerUserId,
                userId = s.userId.value,
                // Only an in-app payer can be paid back here; the payer records for anyone, others for themselves.
                canRecord = e.payerUserId != null && s.userId != e.payerUserId && (userId == e.payerUserId || s.userId == userId),
            )
        } +
            if (unclaimedSubunits > 0L) {
                listOf(
                    DetailShareUi(
                        name = "Unclaimed",
                        owedSubunits = unclaimedSubunits,
                        paidSubunits = 0L,
                        remainingSubunits = unclaimedSubunits,
                        unclaimed = true,
                    ),
                )
            } else {
                emptyList()
            }

    // One "now" per data change keeps the relative stamps ("2h") stable within a frame.
    val now = remember(receipts, history) { Clock.System.nowEpochMillis() }
    val receiptUi = receipts.map { r ->
            val by = if (r.uploadedBy == userId) "you" else nameOf(r.uploadedBy)
            ReceiptUi(r.id.value, r.url, r.isPdf, addedLabel = "Added by $by · ${shortDate(r.createdAt)}", mine = r.uploadedBy == userId)
        }
    val pendingUi =
        pendingUploads.map { u ->
            ReceiptUploadUi(
                id = u.id,
                model = if (u.isPdf) null else "file://${u.localPath}",
                isPdf = u.isPdf,
                fraction = u.fraction,
                failed = u.status == ReceiptUploadStatus.FAILED,
            )
        }
    val historyUi =
        // Comments are off for v1, so an old "Maya commented" would point at a thread nobody can open.
        history.filter { it.type != HistoryEventType.COMMENTED }.map { ev ->
            HistoryUi(historyText(ev, e.currency, userId) { nameOf(it) }, relativeTimeLabel(ev.createdAt, now))
        }
    // On a bill's screen a payment shows (and edits) only what it put on this bill; a "Settle up"
    // payment's other bills are left alone (one-time-splits Part B).

    val moderation = rememberModeration()
    var showName by rememberSaveable(expenseId) { mutableStateOf(false) }

    ExpenseDetailScreen(
        state = ExpenseDetailState.Content,
        title = if (showName) e.realTitle else e.title,
        moderation =
            rememberBillModeration(moderation, e, receipts, userId, nameByUser)
                .copy(onShowName = if (e.hiddenTitle != null && !showName) ({ showName = true }) else null),
        category = "",
        payerName = e.payerUserId?.let { nameOf(it) } ?: "Someone",
        dateLabel = expenseDateChipLabel(e.expenseDate, today),
        amountSubunits = e.amountSubunits,
        remainingSubunits = ews.shares.sumOf { it.remainingSubunits } + unclaimedSubunits,
        currencyCode = e.currency,
        splitLabel = if (isItemized) "What each person owes" else "Split between ${ews.shares.size} · ${e.splitMode.lowercase()}",
        splitRows = rows,
        payments = paymentUi,
        receipts = receiptUi,
        pendingUploads = pendingUi,
        historyEvents = historyUi,
        onRetryUpload = { id -> scope.launch { uploadManager?.retry(id) } },
        onCancelUpload = { id -> scope.launch { uploadManager?.cancel(id) } },
        onDeleteReceipt = { id -> scope.launch { activity.deleteReceipt(ReceiptId(id)) } },
        loadPdfPageCount = { url -> getPdfBytes(url)?.let { rasterizer.pageCount(it) } ?: 0 },
        renderPdfPage = { url, page, w -> getPdfBytes(url)?.let { rasterizer.renderPage(it, page, w) } },
        onBack = onBack,
        paymentPayeeName = nameOf(e.payerUserId),
        today = today,
        defaultPaymentMethod = lastMethod,
        onRecordPayment = { debtor, entry ->
            val payer = e.payerUserId
            if (payer == null) {
                "This bill has no payer yet. Pick who paid in Edit bill."
            } else {
                recordBillPayment(
                    settlements,
                    gid,
                    eid,
                    e.currency,
                    from = UserId(debtor),
                    to = payer,
                    actor = userId,
                    amountSubunits = entry.amountSubunits,
                    method = entry.method,
                    date = entry.date,
                    today = today,
                ).also { refused ->
                    if (refused == null && entry.method != null) {
                        lastMethod = entry.method
                        storage.putString(LAST_PAYMENT_METHOD_KEY, entry.method)
                    }
                }
            }
        },
        previewPayment = { id, amount -> paymentPreview(settlements, id, amount, e.currency, scopeExpenseId = eid) },
        onSavePayment = { id, entry ->
            val old = payments.firstOrNull { it.record.id.value == id }?.record
            val dateChanged = old == null || localIsoDate(old.settledAt) != entry.date
            savePaymentEdit(
                settlements,
                id,
                entry.amountSubunits,
                userId,
                scopeExpenseId = eid,
                paymentApp = entry.method,
                settledAt = if (dateChanged) localNoonEpochMillis(entry.date) else null,
            )
        },
        onRemovePayment = { id -> scope.launch { settlements.voidSettlement(SettlementId(id), userId) } },
        onAddProof = { p -> scope.launch { proofs.pickAndAttach(p.chainId) } },
        onRemoveProof = { p -> p.proofId?.let { id -> scope.launch { proofs.remove(id) } } },
        // A plain expense edits via the percent/exact/even editor. An itemized bill splits two ways: the
        // summary-card "Edit bill" action opens the menu/items editor, and the prominent button below opens
        // the claim screen.
        onEdit = onEdit,
        onClaimItems = if (isItemized) ({ onOpenClaim(null) }) else null,
        onFocusItem = { onOpenClaim(it) },
        billPick = billPick,
        onShareItems = onShareItems,
        onShareSplit = if (quickSplit && !isItemized) onShareItems else null,
        onEditBill = if (isItemized) onEditBill else null,
        supersededNotice = supersededNotice,
        onDismissSupersededNotice = { scope.launch { expenses.dismissSupersededNotice(eid) } },
        deleteBody = if (quickSplit) DELETE_QUICK_SPLIT_BODY else DELETE_BILL_BODY,
        // A one-time split goes as a whole, as it does from Home: deleting only its bill would leave the
        // hidden group behind as an empty "Not finished yet" card, with nothing in Recently deleted.
        onDelete = {
            onDeleting()
            scope.launch {
                val deleted =
                    if (quickSplit) {
                        userId?.let { groups.deleteGroup(gid, it) }
                    } else {
                        expenses.deleteExpense(eid)
                    }
                if (deleted is AppResult.Ok) onDeleted()
            }
        },
    )
    ModerationHost(
        moderation,
        onEditBill = if (isItemized) onEditBill else onEdit,
        onLeaveGroup = if (quickSplit) null else onOpenGroupSettings,
    )
}

/** SecureStorage key for the payment method this device used last. */
private const val LAST_PAYMENT_METHOD_KEY = "last_payment_method"
