package app.splitevenly.ui.screen.expense

import app.splitevenly.domain.receipt.ReceiptSource
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.ui.screen.bill.EditBillState
import app.splitevenly.ui.screen.bill.ScanMergeMode
import app.splitevenly.ui.screen.bill.editBillItemUi
import app.splitevenly.ui.screen.bill.mergeReceiptScan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReceiptFillTest {
    private val summary = ReceiptSummary(
        source = ReceiptSource.RECEIPT,
        merchantName = "Cafe",
        kind = null,
        categoryKey = null,
        printedTime = null,
        totalSubunits = 1250,
        currency = "USD",
        shortTitle = null,
    )

    @Test
    fun fillOnlyBlankFields() {
        val result = receiptFill(summary, "Lunch", "My title", 1000)
        assertNull(result.title)
        assertNull(result.amountText)
        assertNull(result.currency)
    }

    @Test
    fun fillsBlankTitleAndAmountButPreservesPickedCurrency() {
        val result = receiptFill(summary, "Lunch", "", 0, currencyPicked = true)
        assertEquals("Lunch", result.title)
        assertEquals("12.50", result.amountText)
        assertNull(result.currency)
    }

    @Test
    fun aTypedZeroIsNotAnEmptyAmount() {
        val result = receiptFill(summary, "Lunch", "", 0, amountEmpty = false)
        assertNull(result.amountText)
        assertNull(result.currency)
    }

    @Test
    fun addingScannedItemsKeepsAnIncompleteTypedItemAndExtra() {
        val typed = EditBillState("Lunch", listOf(editBillItemUi(null, "Typed", 1, 0)), "2.50", "", "", "", "")
        val scanned = EditBillState("Lunch", listOf(editBillItemUi(null, "Scanned", 1, 1250)), "1.50", "", "", "", "")
        val merged = mergeReceiptScan(typed, scanned, ScanMergeMode.ADD).state
        assertEquals(listOf("Typed", "Scanned"), merged.items.map { it.label })
        assertEquals("2.50", merged.taxText)
    }
}
