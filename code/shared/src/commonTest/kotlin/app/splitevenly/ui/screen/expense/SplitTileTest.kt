package app.splitevenly.ui.screen.expense

import kotlin.test.Test
import kotlin.test.assertEquals

/** By share and Exact are hidden from new expenses, but a saved one must still open in its own mode. */
class SplitTileTest {
    @Test
    fun everySavedModeRoundTripsThroughItsWireValue() {
        SplitMode.entries.forEach { assertEquals(it, SplitMode.fromWire(it.wire)) }
    }

    @Test
    fun pausedModesShowAsTheLegacyTile() {
        assertEquals(SplitTile.Evenly, SplitMode.Even.tile())
        assertEquals(SplitTile.Percentage, SplitMode.Percent.tile())
        assertEquals(SplitTile.Legacy, SplitMode.fromWire("SHARE").tile())
        assertEquals(SplitTile.Legacy, SplitMode.fromWire("EXACT").tile())
    }

    @Test
    fun legacyLabelSelectsTheSavedModeAgain() {
        listOf(SplitMode.Share, SplitMode.Exact).forEach { assertEquals(it, SplitMode.fromLabel(it.label)) }
    }

    @Test
    fun receiptRowNamesWhoAndWhenWithoutSayingWhichSplit() {
        val row =
            receiptRowText(
                remote = false,
                read = ReceiptReadUi.None,
                merchant = "Uber",
                printedDate = "2026-11-24",
                printedTime = "23:42",
                scanning = false,
                itemsLine = null,
            )
        assertEquals("Uber · Nov 24, 11:42 PM", row.headline)
        assertEquals("Receipt read", row.caption)
    }

    @Test
    fun aRunningReadShowsItsStatusLineInsteadOfACaption() {
        val itemRead = receiptRowText(false, ReceiptReadUi.None, "Round1", null, null, scanning = true, itemsLine = null)
        assertEquals(ReadProgress.Full, itemRead.progress)
        assertEquals("Round1", itemRead.headline)
        assertEquals(null, itemRead.caption)
        val quickRead = receiptRowText(false, ReceiptReadUi.Reading, null, null, null, scanning = false, itemsLine = null)
        assertEquals(ReadProgress.Quick, quickRead.progress)
        val done = receiptRowText(false, ReceiptReadUi.None, "Round1", null, null, scanning = false, itemsLine = "3 items")
        assertEquals(null, done.progress)
    }

    @Test
    fun clockLabelIsTwelveHour() {
        assertEquals("12:05 AM", clockLabel("00:05"))
        assertEquals("12:30 PM", clockLabel("12:30"))
        assertEquals("9:15 PM", clockLabel("21:15"))
        assertEquals("late", clockLabel("late"))
    }
}
