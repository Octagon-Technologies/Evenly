package app.splitevenly.ui.navigation

import app.splitevenly.core.time.localHour
import app.splitevenly.core.time.localToday
import app.splitevenly.domain.expense.trustedReceiptDate
import app.splitevenly.domain.receipt.ReceiptDraft
import app.splitevenly.domain.receipt.VenueKind
import app.splitevenly.domain.receipt.printedHourOf
import app.splitevenly.domain.receipt.suggestBillTitle
import app.splitevenly.ui.screen.bill.EditBillState
import app.splitevenly.ui.screen.bill.editBillItemUi
import app.splitevenly.ui.screen.expense.format2dp
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** OCR draft → the itemized editor's initial items + extras (never a name — the shared header owns that). */
@OptIn(ExperimentalTime::class)
internal fun ReceiptDraft.toAddEditState(): EditBillState =
    EditBillState(
        // A suggestion only: the screen applies it when the user has not typed a name yet.
        title = suggestBillTitle(merchantName, venueKind, printedHourOf(printedTime), Clock.System.localHour()).orEmpty(),
        items =
            items
                .map { editBillItemUi(null, it.label, it.quantity, it.lineTotalSubunits) }
                .ifEmpty { listOf(editBillItemUi(null, "", 1, 0L)) },
        taxText = if (taxSubunits == 0L) "" else format2dp(taxSubunits / 100.0),
        gratuityText = if (gratuitySubunits == 0L) "" else format2dp(gratuitySubunits / 100.0),
        tipText = if (tipSubunits == 0L) "" else format2dp(tipSubunits / 100.0),
        discountText = if (discountSubunits == 0L) "" else format2dp(discountSubunits / 100.0),
        otherChargesText = if (otherChargesSubunits == 0L) "" else format2dp(otherChargesSubunits / 100.0),
        verified = verified,
        categoryKey = if (venueKind == VenueKind.GROCERY) "groceries" else "food",
        receiptDate = trustedReceiptDate(printedDate, Clock.System.localToday()),
        merchantName = merchantName,
        printedTime = printedTime,
        detectedTotalSubunits = detectedTotalSubunits,
        receiptCurrency = currency,
    )

