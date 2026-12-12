package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.splitevenly.core.time.localHour
import app.splitevenly.domain.expense.CategoryHistoryEntry
import app.splitevenly.domain.expense.ExpenseWithShares
import app.splitevenly.domain.receipt.ReceiptOcr
import app.splitevenly.domain.receipt.ReceiptOcrFile
import app.splitevenly.domain.receipt.ScanOutcome
import app.splitevenly.domain.receipt.printedHourOf
import app.splitevenly.domain.receipt.suggestBillTitle
import app.splitevenly.platform.PickSource
import app.splitevenly.platform.PickedFile
import app.splitevenly.ui.screen.expense.ReceiptReadUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * Runs the receipt quick read for "Split one amount" and holds its state for the editor. Lives in the route
 * (it needs [ReceiptOcr] and a clock), kept out of `LedgerRoutes.kt` because that file is over its size
 * ceiling. A new read cancels the one in flight, so replacing a receipt never lets the old answer land.
 *
 * The line-by-line read starts at the same moment as the quick read rather than after it. It needs nothing
 * from the quick read (only the quick read's verdict decides whether it is used), so waiting cost the whole
 * quick read (~1.4s) on every restaurant receipt. The price is a Sonnet call (~$0.04) on receipts that turn
 * out not to be itemized, which the server bills even when the client cancels.
 */
@Stable
class ReceiptQuickRead internal constructor(
    private val ocr: ReceiptOcr,
    private val groupId: String,
    private val scope: CoroutineScope,
) {
    var state by mutableStateOf<ReceiptReadUi>(ReceiptReadUi.None)
        private set
    private var job: Job? = null
    private var itemized: Deferred<ScanOutcome>? = null

    /** The pages being read and where they came from, kept so "Split by item" can run the full scan on the
     *  same receipt without asking the user to pick it again. */
    var files: List<PickedFile> = emptyList()
        private set
    var source: PickSource? = null
        private set

    fun start(
        files: List<PickedFile>,
        source: PickSource,
    ) {
        job?.cancel()
        itemized?.cancel()
        itemized = null
        if (files.isEmpty()) return
        this.files = files
        this.source = source
        state = ReceiptReadUi.Reading
        val ocrFiles = files.map { ReceiptOcrFile(it.bytes, it.mimeType) }
        itemized = scope.async { ocr.extract(ocrFiles, groupId) }
        job =
            scope.launch {
                val summary = ocr.summarize(ocrFiles, groupId)
                state =
                    if (summary == null) {
                        ReceiptReadUi.Unreadable
                    } else {
                        val title =
                            suggestBillTitle(
                                merchant = summary.merchantName,
                                kind = summary.kind,
                                printedHour = printedHourOf(summary.printedTime),
                                fallbackHour = Clock.System.localHour(),
                                modelTitle = summary.shortTitle,
                            )
                        ReceiptReadUi.Read(summary, title)
                    }
            }
    }

    /** Hands over the line-by-line read already running on these pages; the caller now owns cancelling it. */
    fun takeItemized(): Deferred<ScanOutcome>? = itemized.also { itemized = null }

    /** The receipt was removed: forget the read, but leave whatever it already filled in. */
    fun clear() {
        job?.cancel()
        itemized?.cancel()
        itemized = null
        state = ReceiptReadUi.None
        files = emptyList()
        source = null
    }
}

/** The line-by-line read: the one already [inFlight] for these pages if there is one, else a fresh call. */
suspend fun ReceiptOcr.extractOrAwait(
    inFlight: Deferred<ScanOutcome>?,
    files: List<PickedFile>,
    groupId: String,
): ScanOutcome {
    if (inFlight == null) return extract(files.map { ReceiptOcrFile(it.bytes, it.mimeType) }, groupId = groupId)
    return try {
        inFlight.await()
    } catch (e: CancellationException) {
        // The scan was cancelled while waiting: stop the read it was waiting on too.
        inFlight.cancel()
        throw e
    }
}

@Composable
fun rememberReceiptQuickRead(
    ocr: ReceiptOcr,
    groupId: String,
): ReceiptQuickRead {
    val scope = rememberCoroutineScope()
    return remember(ocr, groupId) { ReceiptQuickRead(ocr, groupId, scope) }
}

/** The group's expenses (newest first) as category history: only the ones someone filed under a category. */
fun categoryHistoryOf(expenses: List<ExpenseWithShares>?): List<CategoryHistoryEntry> =
    expenses.orEmpty().mapNotNull { e -> e.expense.categoryId?.let { CategoryHistoryEntry(e.expense.title, it) } }
