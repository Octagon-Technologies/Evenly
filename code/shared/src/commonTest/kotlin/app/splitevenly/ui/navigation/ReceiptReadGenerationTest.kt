package app.splitevenly.ui.navigation

import app.splitevenly.data.upload.StagedReceipt
import app.splitevenly.domain.receipt.ReceiptDraft
import app.splitevenly.domain.receipt.ReceiptDraftItem
import app.splitevenly.domain.receipt.ReceiptOcr
import app.splitevenly.domain.receipt.ReceiptOcrFile
import app.splitevenly.domain.receipt.ReceiptSource
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.domain.receipt.ReceiptTransfer
import app.splitevenly.domain.receipt.ScanOutcome
import app.splitevenly.domain.receipt.SummaryOutcome
import app.splitevenly.domain.receipt.VenueKind
import app.splitevenly.platform.PickSource
import app.splitevenly.platform.PickedFile
import app.splitevenly.ui.screen.expense.ReceiptReadFailure
import app.splitevenly.ui.screen.expense.ReceiptReadUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptReadGenerationTest {
    /** A transport whose reply can arrive even after its coroutine has been cancelled. */
    private class DelayedOcr : ReceiptOcr {
        var reply: Continuation<SummaryOutcome>? = null
        var extraction: ScanOutcome = ScanOutcome.NoReceiptFound
        override suspend fun extract(
            files: List<ReceiptOcrFile>,
            groupId: String?,
            onTransfer: (ReceiptTransfer) -> Unit,
        ): ScanOutcome = extraction

        override suspend fun summarize(
            files: List<ReceiptOcrFile>,
            groupId: String?,
            onTransfer: (ReceiptTransfer) -> Unit,
        ): SummaryOutcome = suspendCoroutine { reply = it }

        fun answer(merchant: String) {
            val summary = ReceiptSummary(ReceiptSource.RECEIPT, merchant, null, null, null,
                totalSubunits = 1200, currency = "USD", shortTitle = merchant)
            respond(SummaryOutcome.Read(summary))
        }

        fun respond(outcome: SummaryOutcome) {
            val callback = checkNotNull(reply)
            reply = null
            callback.resume(outcome)
        }
    }

    private fun reader(
        ocr: ReceiptOcr,
        discarded: MutableList<String> = mutableListOf(),
        appendPages: Boolean = false,
        mayRead: () -> Boolean = { true },
    ) = ReceiptQuickRead(ocr, "group", null, null, appendPages, mayRead, discardFiles = { pages ->
        discarded.addAll(pages.map { it.id })
    }) { files ->
        files.map { StagedReceipt(it.name, it.name, it.mimeType, "jpg", 1, it.name) }
    }

    private fun pick(reader: ReceiptQuickRead, name: String) {
        reader.start(listOf(PickedFile(name, "image/jpeg", byteArrayOf(1))), PickSource.Photos, itemsOnly = false)
        reader.firstFrame(checkNotNull(reader.card).readId)
    }

    @Test
    fun lateReplyAfterCancelIsIgnored() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val ocr = DelayedOcr()
            val reader = reader(ocr)
            pick(reader, "first")
            runCurrent()
            reader.cancel()
            ocr.answer("Late merchant")
            advanceTimeBy(1_000)
            runCurrent()
            assertNull(reader.handoff)
            assertNull(reader.card)
            assertTrue(reader.receipts.isEmpty())
            assertEquals(ReceiptReadUi.None, reader.read)
        } finally {
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun handoffCanBeConsumedOnlyOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val ocr = DelayedOcr()
            val reader = reader(ocr)
            pick(reader, "first")
            runCurrent()
            ocr.answer("Cafe")
            runCurrent()
            val result = assertNotNull(reader.handoff)
            assertTrue(reader.consumeHandoff(result.readId))
            assertFalse(reader.consumeHandoff(result.readId))
            assertEquals(listOf("first"), reader.receipts.map { it.id })
        } finally {
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun cancelledReplacementRestoresPreviousReceiptAndRead() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val ocr = DelayedOcr()
            val reader = reader(ocr)
            pick(reader, "original")
            runCurrent()
            ocr.answer("Original merchant")
            runCurrent()
            assertTrue(reader.consumeHandoff(assertNotNull(reader.handoff).readId))
            val original = reader.read

            pick(reader, "replacement")
            runCurrent()
            reader.cancel()
            ocr.answer("Replacement merchant")
            runCurrent()
            assertNull(reader.handoff)
            assertEquals(listOf("original"), reader.receipts.map { it.id })
            assertEquals(original, reader.read)
        } finally {
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun unreadablePickClosesAndDiscardsOnceThenNextPickClearsNotice() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val ocr = DelayedOcr()
            val discarded = mutableListOf<String>()
            val reader = reader(ocr, discarded)
            pick(reader, "bad")
            runCurrent()
            ocr.respond(SummaryOutcome.Unreadable)
            advanceUntilIdle()
            assertTrue(reader.unreadable)
            assertNull(reader.card)
            assertNull(reader.handoff)
            assertTrue(reader.receipts.isEmpty())
            reader.cancel()
            pick(reader, "next")
            assertFalse(reader.unreadable)
            runCurrent()
            ocr.respond(SummaryOutcome.NotReceipt)
            runCurrent()
            reader.cancel()
            advanceUntilIdle()
            assertEquals(listOf("bad", "next"), discarded)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun unreadableReplacementOrExtraPageKeepsOriginal() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (append in listOf(false, true)) {
                val ocr = DelayedOcr()
                val discarded = mutableListOf<String>()
                val reader = reader(ocr, discarded, append)
                pick(reader, "original")
                runCurrent()
                ocr.answer("Cafe")
                advanceUntilIdle()
                assertTrue(reader.consumeHandoff(assertNotNull(reader.handoff).readId))
                val original = reader.read
                if (append) {
                    ocr.extraction = ScanOutcome.Failed()
                    reader.start(listOf(PickedFile("bad", "image/jpeg", byteArrayOf(1))), PickSource.Photos, itemsOnly = true)
                    reader.firstFrame(assertNotNull(reader.card).readId)
                } else {
                    pick(reader, "bad")
                    runCurrent()
                    ocr.respond(SummaryOutcome.Unreadable)
                }
                advanceUntilIdle()
                assertTrue(reader.unreadable)
                assertNull(reader.handoff)
                assertEquals(original, reader.read)
                assertEquals(listOf("original"), reader.receipts.map { it.id })
                assertEquals(listOf("bad"), discarded)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun cancelDiscardsThePickForGood() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val ocr = DelayedOcr()
            val discarded = mutableListOf<String>()
            val reader = reader(ocr, discarded)
            pick(reader, "first")
            runCurrent()
            reader.cancel()
            assertTrue(reader.receipts.isEmpty())
            ocr.respond(SummaryOutcome.Unreadable)
            runCurrent()
            assertFalse(reader.unreadable)
            advanceUntilIdle()
            assertTrue(reader.receipts.isEmpty())
            assertEquals(listOf("first"), discarded)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun skipReadingWhenOfflineCommitsTheStagedReceipt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val ocr = DelayedOcr()
            val reader = reader(ocr)
            pick(reader, "first")
            runCurrent()
            ocr.respond(SummaryOutcome.Offline)
            runCurrent()
            reader.manual()
            advanceUntilIdle()
            val result = assertNotNull(reader.handoff)
            assertTrue(result.manual)
            assertTrue(reader.consumeHandoff(result.readId))
            assertEquals(listOf("first"), reader.receipts.map { it.id })
            assertNull(reader.card)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun staleGenerationAndDuplicateReplyCannotFinish() {
        val read = ReadGeneration()
        val first = read.start()
        val second = read.start()
        assertFalse(read.finish(first))
        assertTrue(read.finish(second))
        assertFalse(read.finish(second))
    }

    /** Fails the test if anything is sent. */
    private object NoSendOcr : ReceiptOcr {
        override suspend fun extract(files: List<ReceiptOcrFile>, groupId: String?, onTransfer: (ReceiptTransfer) -> Unit): ScanOutcome =
            error("sent without consent")

        override suspend fun summarize(files: List<ReceiptOcrFile>, groupId: String?, onTransfer: (ReceiptTransfer) -> Unit): SummaryOutcome =
            error("sent without consent")
    }

    @Test
    fun withoutConsentThePhotoIsAttachedAndNothingIsSent() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (itemsOnly in listOf(false, true)) {
                val reader = reader(NoSendOcr, mayRead = { false })
                reader.start(listOf(PickedFile("photo", "image/jpeg", byteArrayOf(1))), PickSource.Photos, itemsOnly)
                assertNull(reader.card)
                runCurrent()
                assertTrue(reader.consumeHandoff(assertNotNull(reader.handoff).readId))
                assertEquals(listOf("photo"), reader.receipts.map { it.id })
                assertTrue(reader.unread)
                reader.readAttached(itemsOnly)
                reader.itemizeAttached()
                runCurrent()
                assertNull(reader.card)
                assertFalse(reader.unreadable)
            }
        } finally {
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun readItAfterAllowingKeepsThePhotoWhenCancelledAndFillsWhenFinished() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var allowed = false
            val ocr = DelayedOcr()
            val discarded = mutableListOf<String>()
            val reader = reader(ocr, discarded, mayRead = { allowed })
            reader.start(listOf(PickedFile("photo", "image/jpeg", byteArrayOf(1))), PickSource.Photos, itemsOnly = false)
            runCurrent()
            reader.consumeHandoff(assertNotNull(reader.handoff).readId)

            allowed = true
            reader.readAttached(itemsOnly = false)
            runCurrent()
            reader.cancel()
            advanceUntilIdle()
            assertEquals(listOf("photo"), reader.receipts.map { it.id })
            assertTrue(reader.unread)
            assertTrue(discarded.isEmpty())

            reader.readAttached(itemsOnly = false)
            runCurrent()
            ocr.answer("Cafe")
            runCurrent()
            assertTrue(reader.consumeHandoff(assertNotNull(reader.handoff).readId))
            assertTrue(reader.read is ReceiptReadUi.Read)
            assertFalse(reader.unread)
            assertEquals(listOf("photo"), reader.receipts.map { it.id })
        } finally {
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    /** Replies in the order the server streams them, each when the test says so. */
    private class StreamedOcr : ReceiptOcr {
        val summary = CompletableDeferred<SummaryOutcome>()
        val draft = CompletableDeferred<ScanOutcome.Success>()
        val items = CompletableDeferred<ScanOutcome>()

        override suspend fun extract(files: List<ReceiptOcrFile>, groupId: String?, onTransfer: (ReceiptTransfer) -> Unit) = items.await()

        override suspend fun extractWithSummary(
            files: List<ReceiptOcrFile>, groupId: String?, onTransfer: (ReceiptTransfer) -> Unit,
            onDraft: (ScanOutcome.Success) -> Unit, onSummary: (SummaryOutcome) -> Unit,
        ): ScanOutcome = coroutineScope {
            val sending = launch { onDraft(draft.await()) }
            launch { onSummary(summary.await()) }
            items.await().also { sending.cancel() }
        }
    }

    private val restaurant = SummaryOutcome.Read(
        ReceiptSummary(ReceiptSource.RECEIPT, "Tavolo", VenueKind.RESTAURANT, null, null, totalSubunits = 3000, currency = "USD", shortTitle = null),
    )

    private fun scan(soup: Long, verified: Boolean = true) = ScanOutcome.Success(
        ReceiptDraft("USD", listOf(ReceiptDraftItem("Soup", 1, soup), ReceiptDraftItem("Pasta", 1, 3000 - soup)), 0, 0, 0, 0, 0, 3000, verified),
    )

    private fun ReceiptQuickRead.totals() = assertNotNull(scanned).items.map { it.totalText }

    private fun reading(block: suspend TestScope.(StreamedOcr, ReceiptQuickRead) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val ocr = StreamedOcr()
            val reader = reader(ocr)
            pick(reader, "photo")
            runCurrent()
            block(ocr, reader)
        } finally {
            advanceUntilIdle()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aFirstDraftOpensTheEditorAndTheFullReadFollows() = reading { ocr, reader ->
        ocr.summary.complete(restaurant)
        ocr.draft.complete(scan(1000))
        runCurrent()
        val result = assertNotNull(reader.handoff, "no pause before the editor opens")
        assertTrue(result.unchecked)
        assertTrue(reader.consumeHandoff(result.readId))
        assertFalse(assertNotNull(reader.check).done)
        assertFalse(reader.consumeCheck(result.readId), "nothing to apply yet")

        ocr.items.complete(scan(1200))
        runCurrent()
        assertTrue(assertNotNull(reader.check).done)
        assertTrue(reader.consumeCheck(result.readId))
        assertNull(reader.check)
        assertEquals(listOf("12.00", "18.00"), reader.totals())
    }

    @Test
    fun aFullReadThatBeatsTheDraftNeedsNoCheck() = reading { ocr, reader ->
        ocr.items.complete(scan(1000))
        ocr.summary.complete(restaurant)
        runCurrent()
        val result = assertNotNull(reader.handoff)
        assertFalse(result.unchecked)
        reader.consumeHandoff(result.readId)
        assertNull(reader.check)
    }

    @Test
    fun aCheckThatFailsOrTakesTooLongEndsWithoutAReading() {
        for (fails in listOf(true, false)) {
            reading { ocr, reader ->
                ocr.summary.complete(restaurant)
                ocr.draft.complete(scan(1000))
                runCurrent()
                reader.consumeHandoff(assertNotNull(reader.handoff).readId)
                if (fails) ocr.items.complete(ScanOutcome.Failed()) else advanceTimeBy(30_001)
                runCurrent()
                val check = assertNotNull(reader.check)
                assertTrue(check.done)
                assertNull(check.final)
                assertTrue(reader.consumeCheck(check.readId))
                assertEquals(listOf("10.00", "20.00"), reader.totals())
            }
        }
    }

    @Test
    fun removingThePhotoDoesNotLeaveTheItemsUnchecked() = reading { ocr, reader ->
        ocr.summary.complete(restaurant)
        ocr.draft.complete(scan(1000))
        runCurrent()
        reader.consumeHandoff(assertNotNull(reader.handoff).readId)
        reader.removed()
        ocr.items.complete(scan(1000))
        runCurrent()
        assertNotNull(assertNotNull(reader.check).final)
    }

    @Test
    fun aScanOverExistingItemsWaitsForTheFullRead() = reading { ocr, reader ->
        reader.editorHasItems = true
        ocr.summary.complete(restaurant)
        ocr.draft.complete(scan(1000))
        runCurrent()
        assertNull(reader.handoff)
        ocr.items.complete(scan(1000))
        runCurrent()
        assertFalse(assertNotNull(reader.handoff).unchecked)
    }

    @Test
    fun aFailedQuickReadLetsTheItemReadAnswer() = reading { ocr, reader ->
        ocr.summary.complete(SummaryOutcome.NotReceipt)
        runCurrent()
        assertNull(assertNotNull(reader.card).failure)
        ocr.items.complete(scan(1000))
        runCurrent()
        assertEquals(2, assertNotNull(assertNotNull(reader.handoff).draft).items.size)
    }

    @Test
    fun whenBothReadsFindNothingTheQuickReadsReasonIsShown() = reading { ocr, reader ->
        ocr.summary.complete(SummaryOutcome.NotReceipt)
        ocr.items.complete(ScanOutcome.Failed())
        runCurrent()
        assertEquals(ReceiptReadFailure.NotReceipt, assertNotNull(reader.card).failure)
    }
}
