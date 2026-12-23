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
        override suspend fun extract(
            files: List<ReceiptOcrFile>,
            groupId: String?,
            onTransfer: (ReceiptTransfer) -> Unit,
        ): ScanOutcome = ScanOutcome.NoReceiptFound

        override suspend fun summarize(
            files: List<ReceiptOcrFile>,
            groupId: String?,
            onTransfer: (ReceiptTransfer) -> Unit,
        ): SummaryOutcome = suspendCoroutine { reply = it }

        fun answer(merchant: String) {
            val summary = ReceiptSummary(ReceiptSource.RECEIPT, merchant, null, null, null,
                totalSubunits = 1200, currency = "USD", shortTitle = merchant)
            val callback = checkNotNull(reply)
            reply = null
            callback.resume(SummaryOutcome.Read(summary))
        }
    }

    private fun reader(ocr: ReceiptOcr) = ReceiptQuickRead(ocr, "group", null, null, false) { files ->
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
    fun staleGenerationAndDuplicateReplyCannotFinish() {
        val read = ReadGeneration()
        val first = read.start()
        val second = read.start()
        assertFalse(read.finish(first))
        assertTrue(read.finish(second))
        assertFalse(read.finish(second))
    }
}
