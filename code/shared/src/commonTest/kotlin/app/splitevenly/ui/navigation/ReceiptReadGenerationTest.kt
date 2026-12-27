package app.splitevenly.ui.navigation

import app.splitevenly.data.upload.StagedReceipt
import app.splitevenly.domain.receipt.ReceiptOcr
import app.splitevenly.domain.receipt.ReceiptOcrFile
import app.splitevenly.domain.receipt.ReceiptSource
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.domain.receipt.ReceiptTransfer
import app.splitevenly.domain.receipt.ScanOutcome
import app.splitevenly.domain.receipt.SummaryOutcome
import app.splitevenly.platform.PickSource
import app.splitevenly.platform.PickedFile
import app.splitevenly.ui.screen.expense.ReceiptReadUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
            advanceTimeBy(701)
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
            advanceTimeBy(701)
            runCurrent()
            assertTrue(reader.consumeHandoff(assertNotNull(reader.handoff).readId))
            val original = reader.read

            pick(reader, "replacement")
            runCurrent()
            reader.cancel()
            ocr.answer("Replacement merchant")
            advanceTimeBy(701)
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
            assertNull(reader.undo)
            assertTrue(reader.receipts.isEmpty())
            reader.cancel()
            pick(reader, "next")
            assertFalse(reader.unreadable)
            runCurrent()
            ocr.respond(SummaryOutcome.NotReceipt)
            runCurrent()
            reader.cancel()
            advanceUntilIdle()
            assertNull(reader.undo)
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
    fun lateUnreadableAfterCancelCannotPreventUndo() = runTest {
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
            assertNotNull(reader.undo).invoke()
            advanceUntilIdle()
            assertEquals(listOf("first"), reader.receipts.map { it.id })
            assertTrue(discarded.isEmpty())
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
            advanceTimeBy(701)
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
}
