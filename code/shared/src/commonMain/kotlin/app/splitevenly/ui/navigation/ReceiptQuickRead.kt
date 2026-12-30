package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.splitevenly.core.time.localHour
import app.splitevenly.domain.expense.CategoryHistoryEntry
import app.splitevenly.domain.expense.ExpenseWithShares
import app.splitevenly.domain.receipt.ReceiptOcr
import app.splitevenly.domain.receipt.ReceiptOcrFile
import app.splitevenly.domain.receipt.ReceiptTransfer
import app.splitevenly.domain.receipt.ScanOutcome
import app.splitevenly.domain.receipt.ScanTiming
import app.splitevenly.domain.receipt.SummaryOutcome
import app.splitevenly.domain.receipt.looksItemized
import app.splitevenly.domain.receipt.printedHourOf
import app.splitevenly.domain.receipt.suggestBillTitle
import app.splitevenly.data.upload.ReceiptUploadManager
import app.splitevenly.data.upload.StagedReceipt
import app.splitevenly.platform.AiReceiptConsent
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.EvAnalytics
import app.splitevenly.platform.PickSource
import app.splitevenly.platform.PickedFile
import app.splitevenly.ui.screen.bill.EditBillState
import app.splitevenly.ui.screen.bill.ItemCheck
import app.splitevenly.ui.screen.expense.ReceiptReadUi
import app.splitevenly.ui.screen.expense.ReceiptReadingUi
import app.splitevenly.ui.screen.expense.ReceiptReadPhase
import app.splitevenly.ui.screen.expense.ReceiptReadFailure
import app.splitevenly.ui.screen.expense.ReceiptHandoff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.TimeSource

/** All mutations of a read happen on the UI dispatcher. A generation is consumable exactly once. */
internal class ReadGeneration {
    var id = 0L
        private set
    private var pending = false

    fun start(): Long {
        pending = true
        return ++id
    }

    fun isPending(id: Long): Boolean = pending && this.id == id

    fun finish(id: Long): Boolean {
        if (!isPending(id)) return false
        pending = false
        return true
    }

    fun invalidate() {
        ++id
        pending = false
    }
}

/** Route-scoped read session. The old attachment and draft stay intact until the new read hands over. */
@Stable
internal class ReceiptQuickRead(
    private val ocr: ReceiptOcr,
    private val groupId: String,
    private val uploadManager: ReceiptUploadManager?,
    private val analytics: EvAnalytics?,
    private val appendPages: Boolean,
    // Checked before every send. False attaches the pages without any network read.
    private val mayReadWithAi: () -> Boolean,
    private val discardFiles: suspend (List<StagedReceipt>) -> Unit = { uploadManager?.discardStaged(it) },
    private val stageFiles: suspend (List<PickedFile>) -> List<StagedReceipt> = { uploadManager?.stage(it).orEmpty() },
) : ViewModel() {
    var card by mutableStateOf<ReceiptReadingUi?>(null)
        private set
    var receipts by mutableStateOf<List<StagedReceipt>>(emptyList())
    var read by mutableStateOf<ReceiptReadUi>(ReceiptReadUi.None)
        private set
    var scanned by mutableStateOf<EditBillState?>(null)
        private set
    var handoff by mutableStateOf<ReceiptHandoff?>(null)
        private set
    var unreadable by mutableStateOf(false)
        private set

    /** The attached pages were added without AI, so the editor offers to read them. */
    var unread by mutableStateOf(false)
        private set

    /** Set while the items in the editor are a first draft, until [consumeCheck] applies the full read of that photo. */
    var check by mutableStateOf<ItemCheck?>(null)
        private set
    private var checkJob: Job? = null

    /** A scan over existing items asks whether to add or replace, and that question should wait for the final items. */
    var editorHasItems = false

    private val generation = ReadGeneration()
    private val removals = DeferredRemovals()
    private var job: Job? = null
    private var waitJob: Job? = null
    private var sendJob: Job? = null
    private var itemized: Deferred<ScanOutcome>? = null
    private var attempt: Attempt? = null
    private var lastPick: Pick? = null
    // Saved pages no longer belong to the editor.
    var attachedIds: Set<String> = emptySet()

    private class Pick(
        val files: List<PickedFile>,
        val source: PickSource,
        val staged: Deferred<List<StagedReceipt>>,
        val replace: Boolean,
        val itemsOnly: Boolean,
        val autoItems: Boolean,
        val alreadyAttached: Boolean = false,
        val startStaging: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    )

    private class Attempt(val id: Long, val pick: Pick) {
        val started = TimeSource.Monotonic.markNow()
        var firstFeedback: Long? = null
        var reply: Long? = null
        var quick: ReceiptReadUi.Read? = null
        var draft: EditBillState? = null
        /** [draft] is a first draft: the full read is still running. */
        var unchecked = false
        var itemReadRan = false
        var scanId: String? = null
        var failure: ReceiptReadFailure? = null
        var reported = false
        var staged: List<StagedReceipt> = emptyList()
        var manual = false
        var reportAs: Attempt? = null
        var withoutAi = false
        fun elapsed() = started.elapsedNow().inWholeMilliseconds
    }

    fun start(files: List<PickedFile>, source: PickSource, itemsOnly: Boolean, autoItems: Boolean = true) {
        if (files.isEmpty()) return
        attempt?.let { previous ->
            generation.invalidate()
            stopJobs()
            report(previous, if (previous.failure != null) AnalyticsEvents.SCAN_FAILED else AnalyticsEvents.SCAN_CANCELLED)
            previous.pick.startStaging.complete(Unit)
            if (!previous.pick.alreadyAttached) {
                removals.schedule("superseded-${previous.id}") { discardPick(previous.pick) }
            }
        }
        val replacing = !appendPages && receipts.isNotEmpty()
        val ready = CompletableDeferred<Unit>()
        val staged = CoroutineScope(Dispatchers.Main.immediate).async {
            ready.await()
            // Staging belongs to the attachment even if the read is cancelled. Finish writing, then
            // either commit or dispose of the sandbox copy through the attempt's cancellation path.
            withContext(NonCancellable) { stageFiles(files) }
        }
        val pick = Pick(files, source, staged, replacing, itemsOnly, autoItems, startStaging = ready)
        if (mayReadWithAi()) begin(pick) else attachWithoutAi(pick)
    }

    /** Hands the pages over through the same path as "I'll type it myself", with no read and no scan events. */
    private fun attachWithoutAi(pick: Pick) {
        generation.invalidate()
        stopJobs()
        val current = Attempt(generation.start(), pick).also {
            it.withoutAi = true
            it.reported = true
        }
        attempt = current
        card = null
        unreadable = false
        handoff = null
        pick.startStaging.complete(Unit)
        job = viewModelScope.launch {
            try {
                current.staged = pick.staged.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation.finish(current.id)) {
                    attempt = null
                    unreadable = true
                }
                return@launch
            }
            commit(current, manual = false)
        }
    }

    fun retry() {
        val previous = attempt ?: return
        if (!mayReadWithAi()) return manual()
        report(previous, AnalyticsEvents.SCAN_FAILED)
        begin(previous.pick)
    }

    fun itemizeAttached() = readAttached(itemsOnly = true)

    /** Reads the pages already attached, never a re-pick. */
    fun readAttached(itemsOnly: Boolean) {
        val picked = lastPick ?: return
        if (receipts.isEmpty() || card != null || !mayReadWithAi()) return
        begin(Pick(picked.files, picked.source, picked.staged, false, itemsOnly, !itemsOnly, alreadyAttached = true))
    }

    private fun begin(pick: Pick) {
        generation.invalidate()
        stopJobs()
        val id = generation.start()
        ScanTiming.begin()
        val current = Attempt(id, pick)
        attempt = current
        unreadable = false
        handoff = null
        card = ReceiptReadingUi(id, pick.files.size, pick.source == PickSource.Files, pick.itemsOnly)
        analytics?.capture(AnalyticsEvents.SCAN_STARTED, baseProps(current))
        waitJob = viewModelScope.launch {
            delay(10_000)
            if (generation.isPending(id)) card = card?.copy(waitSeconds = 10)
            delay(20_000)
            if (generation.isPending(id)) card = card?.copy(waitSeconds = 30)
        }
        job = viewModelScope.launch {
            try {
                val files = pick.files.map { ReceiptOcrFile(it.bytes, it.mimeType) }
                val summaryReady = CompletableDeferred<SummaryOutcome>()
                val firstDraft = CompletableDeferred<ScanOutcome.Success>()
                // Sending starts before the local copy is written. When both reads run they share one upload,
                // and the summary decides if the speculative item read is needed.
                if (pick.itemsOnly && appendPages) {
                    // The bill editor saves by itself as items land, so it only ever takes the full read.
                    itemized = viewModelScope.async { ocr.extract(files, groupId, transfer(current)) }
                } else if (pick.itemsOnly || pick.autoItems) {
                    itemized = viewModelScope.async {
                        ocr.extractWithSummary(files, groupId, transfer(current), { firstDraft.complete(it) }) { summaryReady.complete(it) }
                    }
                }
                current.itemReadRan = itemized != null
                current.staged = pick.staged.await()
                ScanTiming.step("local copy staged")
                if (!valid(current)) return@launch
                // The quick read could make nothing of the photo. The item read is the stronger of the two, so it
                // gets to answer before this counts as a failure.
                var quickFailure: ReceiptReadFailure? = null
                if (!pick.itemsOnly) {
                    when (val summary = if (pick.autoItems) summaryReady.await() else ocr.summarize(files, groupId, transfer(current))) {
                        is SummaryOutcome.Read -> {
                            if (!valid(current)) return@launch
                            val value = summary.summary
                            current.quick = ReceiptReadUi.Read(
                                value,
                                suggestBillTitle(value.merchantName, value.kind, printedHourOf(value.printedTime),
                                    Clock.System.localHour(), value.shortTitle),
                            )
                            if (!pick.autoItems || !value.looksItemized()) {
                                itemized?.cancel()
                                succeed(current)
                                return@launch
                            }
                            card = card?.copy(phase = ReceiptReadPhase.Items, found = current.quick?.summary)
                        }
                        else -> {
                            if (!valid(current)) return@launch
                            val failure = when (summary) {
                                SummaryOutcome.Offline -> ReceiptReadFailure.Offline
                                SummaryOutcome.Cooldown -> ReceiptReadFailure.Cooldown
                                SummaryOutcome.NotReceipt -> ReceiptReadFailure.NotReceipt
                                else -> ReceiptReadFailure.Unreadable
                            }
                            val final = failure == ReceiptReadFailure.Offline || failure == ReceiptReadFailure.Cooldown
                            if (final || itemized == null) {
                                itemized?.cancel()
                                fail(current, failure)
                                return@launch
                            }
                            quickFailure = failure
                        }
                    }
                }
                val full = itemized ?: return@launch
                val early = select<ScanOutcome.Success?> {
                    full.onAwait { null }
                    if (!editorHasItems) firstDraft.onAwait { it }
                }
                if (!valid(current)) return@launch
                if (early != null) {
                    current.draft = early.draft.toAddEditState()
                    current.scanId = early.scanId
                    current.unchecked = true
                    succeed(current)
                    return@launch
                }
                val outcome = full.await()
                when (outcome) {
                    is ScanOutcome.Success -> {
                        current.draft = outcome.draft.toAddEditState()
                        current.scanId = outcome.scanId
                        succeed(current)
                    }
                    else -> fail(current, quickFailure ?: when (outcome) {
                        ScanOutcome.Offline -> ReceiptReadFailure.Offline
                        is ScanOutcome.Blocked -> ReceiptReadFailure.Cooldown
                        ScanOutcome.NoReceiptFound -> ReceiptReadFailure.NotReceipt
                        else -> ReceiptReadFailure.Unreadable
                    })
                }
            } catch (e: CancellationException) {
                // An intentional cancellation already invalidated this generation. Otherwise surface
                // an interrupted request (for example on return from background).
                if (generation.isPending(current.id)) fail(current, ReceiptReadFailure.Unreadable)
                throw e
            } catch (_: Exception) {
                if (valid(current)) fail(current, ReceiptReadFailure.Unreadable)
            }
        }
    }

    private fun transfer(current: Attempt): (ReceiptTransfer) -> Unit = { phase ->
        viewModelScope.launch {
            if (generation.isPending(current.id) && card?.phase != ReceiptReadPhase.Items &&
                card?.phase != ReceiptReadPhase.Success && card?.failure == null
            ) {
                sendJob?.cancel()
                card = card?.copy(
                    phase = when (phase) {
                        ReceiptTransfer.Sending -> ReceiptReadPhase.Sending
                        ReceiptTransfer.Reading -> ReceiptReadPhase.Reading
                    },
                    slowSending = false,
                )
                if (phase == ReceiptTransfer.Sending) {
                    sendJob = viewModelScope.launch {
                        delay(1_000)
                        if (generation.isPending(current.id) && card?.phase == ReceiptReadPhase.Sending) {
                            card = card?.copy(slowSending = true)
                        }
                    }
                }
            }
        }
    }

    private fun valid(current: Attempt): Boolean {
        if (generation.isPending(current.id)) return true
        analytics?.capture(AnalyticsEvents.RECEIPT_READ_LATE_IGNORED, baseProps(current))
        return false
    }

    private fun succeed(current: Attempt) {
        ScanTiming.step("result shown, items=${current.draft?.items?.size}, first draft=${current.unchecked}")
        current.reply = current.elapsed()
        waitJob?.cancel()
        sendJob?.cancel()
        card = card?.copy(
            phase = ReceiptReadPhase.Success,
            found = current.quick?.summary,
            draft = current.draft,
        )
        commit(current, manual = false)
    }

    /** Waits for the full read behind a first draft that has just reached the editor. */
    private fun checkItems(current: Attempt) {
        val first = current.draft ?: return
        val full = itemized ?: return
        // The check outlives this read: a removed photo or a later pick must not leave the items unconfirmed.
        itemized = null
        check = ItemCheck(current.id, first)
        checkJob = viewModelScope.launch {
            try {
                withTimeoutOrNull(CHECK_LIMIT_MS) { full.join() }
                val read = if (full.isCompleted && !full.isCancelled) full.await() as? ScanOutcome.Success else null
                ScanTiming.step("items checked, read=${read != null}")
                check = check?.copy(done = true, final = read?.draft?.toAddEditState())
            } finally {
                full.cancel()
            }
        }
    }

    /** Called in the editor's snapshot write, once it is about to apply a finished [check]. */
    fun consumeCheck(id: Long): Boolean {
        val finished = check?.takeIf { it.readId == id && it.done } ?: return false
        check = null
        if (scanned === finished.first) scanned = finished.final ?: scanned
        return true
    }

    private fun fail(current: Attempt, failure: ReceiptReadFailure) {
        current.reply = current.elapsed()
        current.failure = failure
        waitJob?.cancel()
        sendJob?.cancel()
        if (failure == ReceiptReadFailure.Unreadable) {
            unreadable = true
            cancel()
            return
        }
        if (failure == ReceiptReadFailure.Cooldown) analytics?.capture(AnalyticsEvents.SCAN_BLOCKED, baseProps(current) + ("reason" to "rate_limited"))
        card = card?.copy(failure = failure, found = current.quick?.summary)
    }

    fun firstFrame(id: Long) {
        attempt?.takeIf { it.id == id && it.firstFeedback == null }?.let {
            it.firstFeedback = it.elapsed()
            it.pick.startStaging.complete(Unit)
        }
    }

    fun manual() {
        val previous = attempt ?: return
        generation.invalidate()
        stopJobs()
        previous.pick.startStaging.complete(Unit)
        val current = Attempt(generation.start(), previous.pick).also {
            it.quick = previous.quick
            it.draft = previous.draft.takeUnless { previous.unchecked }
        }
        current.reportAs = previous.reportAs ?: previous
        current.manual = true
        attempt = current
        handoff = null
        job = viewModelScope.launch {
            try {
                current.staged = previous.pick.staged.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A staging failure must still offer the manual escape.
            }
            commit(current, manual = true)
        }
    }

    private fun commit(current: Attempt, manual: Boolean) {
        if (!valid(current)) return
        if (handoff != null) {
            analytics?.capture(AnalyticsEvents.RECEIPT_READ_LATE_IGNORED, baseProps(current))
            return
        }
        current.manual = manual
        handoff = ReceiptHandoff(current.id, current.quick, current.draft, current.pick.replace, manual, current.unchecked)
    }

    /** Called in the editor's snapshot write, making the attachment, field fill and unlock one handoff. */
    fun consumeHandoff(id: Long): Boolean {
        val current = attempt ?: return false
        if (handoff?.readId != id || !generation.finish(id)) return false
        if (!current.pick.alreadyAttached) {
            if (!appendPages) uploadManager?.discardStagedDetached(receipts)
            receipts = if (appendPages) receipts + current.staged else current.staged
            lastPick = current.pick
        }
        // A failed "Read it" leaves the pages unread, so the offer stays.
        val foundNothing = current.quick == null && current.draft == null
        unread = current.withoutAi || (unread && current.pick.alreadyAttached && foundNothing)
        if (!current.pick.alreadyAttached || current.quick != null) read = current.quick ?: ReceiptReadUi.None
        scanned = current.draft ?: scanned.takeIf { appendPages }
        // New items end the check on the old ones. The editor's own warning stays on any it keeps.
        if (current.draft != null) {
            checkJob?.cancel()
            check = null
        }
        if (current.unchecked) checkItems(current)
        handoff = null
        card = null
        attempt = null
        val measured = current.reportAs ?: current
        val event = when {
            measured.failure != null -> AnalyticsEvents.SCAN_FAILED
            current.manual -> AnalyticsEvents.SCAN_CANCELLED
            else -> AnalyticsEvents.SCAN_COMPLETED
        }
        report(measured, event)
        return true
    }

    fun cancel() {
        val current = attempt ?: return
        generation.invalidate()
        stopJobs()
        attempt = null
        card = null
        handoff = null
        val measured = current.reportAs ?: current
        report(measured, if (measured.failure != null) AnalyticsEvents.SCAN_FAILED else AnalyticsEvents.SCAN_CANCELLED)
        val pick = current.pick
        pick.startStaging.complete(Unit)
        val rejected = current.failure == ReceiptReadFailure.Unreadable || current.failure == ReceiptReadFailure.NotReceipt
        if (pick.alreadyAttached) {
            // An itemization pass borrows the attached pages, so a rejection leaves them. Cancelling "Read it"
            // stops the read; the photo was added on its own and stays.
            if (rejected || unread) return
            receipts = emptyList()
            read = ReceiptReadUi.None
            lastPick = null
        }
        // Not viewModelScope: leaving the editor right after Cancel must still delete the sandbox copy.
        CoroutineScope(Dispatchers.Main.immediate).launch { discardPick(pick) }
    }

    fun removed() {
        generation.invalidate()
        stopJobs()
        handoff = null
        lastPick = null
        unread = false
        unreadable = false
        read = ReceiptReadUi.None
    }

    private suspend fun discardPick(pick: Pick) {
        val staged = try {
            pick.staged.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        discardFiles(staged)
    }

    private fun stopJobs() {
        job?.cancel()
        waitJob?.cancel()
        sendJob?.cancel()
        itemized?.cancel()
        itemized = null
    }

    private fun baseProps(current: Attempt): Map<String, Any> = mapOf(
        "page_count" to current.pick.files.size,
        "source" to current.pick.source.name.lowercase(),
        "group_id" to groupId,
        "item_read_ran" to current.itemReadRan,
    )

    private fun report(current: Attempt, event: String) {
        if (current.reported) return
        current.reported = true
        val elapsed = current.elapsed()
        analytics?.capture(event, baseProps(current) + buildMap {
            put("first_feedback_ms", current.firstFeedback ?: elapsed)
            put("read_ms", current.reply ?: elapsed)
            put("editable_ms", elapsed)
            put("duration_ms", elapsed)
            current.failure?.let { put("kind", it.name.lowercase()) }
            current.draft?.let { put("item_count", it.items.size) }
            current.scanId?.let { put("scan_id", it) }
            if (current.unchecked) put("first_draft", true)
        })
    }

    override fun onCleared() {
        val current = attempt
        generation.invalidate()
        stopJobs()
        if (current != null) {
            current.pick.startStaging.complete(Unit)
            report(current, AnalyticsEvents.SCAN_CANCELLED)
            if (!current.pick.alreadyAttached) {
                removals.schedule("abandoned-${current.id}") { discardPick(current.pick) }
            }
        }
        uploadManager?.discardStagedDetached(receipts.filter { it.id !in attachedIds })
    }
}

/** Past this the items stay as they are, with a warning. Twice what a scan that needs the stronger model takes. */
private const val CHECK_LIMIT_MS = 30_000L

@Composable
internal fun rememberReceiptQuickRead(
    ocr: ReceiptOcr,
    groupId: String,
    uploadManager: ReceiptUploadManager?,
    analytics: EvAnalytics?,
    aiConsent: AiReceiptConsent,
    appendPages: Boolean = false,
): ReceiptQuickRead =
    viewModel { ReceiptQuickRead(ocr, groupId, uploadManager, analytics, appendPages, { aiConsent.choice.value == true }) }

/** The group's expenses (newest first) as category history: only the ones someone filed under a category. */
fun categoryHistoryOf(expenses: List<ExpenseWithShares>?): List<CategoryHistoryEntry> =
    expenses.orEmpty().mapNotNull { e -> e.expense.categoryId?.let { CategoryHistoryEntry(e.expense.realTitle, it) } }
