package app.splitevenly.ui.screen.bill

import app.splitevenly.domain.expense.BillExtrasInput
import app.splitevenly.domain.expense.BillTotalProblem
import app.splitevenly.domain.expense.billTotalProblem
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvSpinner
import app.splitevenly.ui.screen.expense.PickedReceiptStrip
import app.splitevenly.ui.screen.expense.PickedReceiptUi
import app.splitevenly.ui.screen.expense.UndoRemoval
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * Editor state for the "By what each had" body: a typed-or-scanned item list plus the bill-level extras.
 * Shared by the add-expense editor and anything else that needs the same item-list surface.
 */
@Stable
class ItemizedBillState {
    var items by mutableStateOf(listOf(editBillItemUi(null, "", 1, 0L)))
    var taxText by mutableStateOf("")
    var gratuityText by mutableStateOf("")
    var otherChargesText by mutableStateOf("")
    var tipText by mutableStateOf("")
    var discountText by mutableStateOf("")

    /**
     * Shows the "couldn't verify" banner after a scan whose amounts didn't reconcile against the receipt's
     * printed total; dismissible for this editing session only (a fresh re-scan re-arms it). BillEditScreen
     * has always honoured [EditBillState.verified]; the add-expense editor silently dropped it, so on the
     * path most people actually take (add expense, itemize, scan) an unverified draft looked clean.
     */
    var showUnverifiedNotice by mutableStateOf(false)

    /** What the full read changed after the first draft was already on screen. Empty hides the notice. */
    var corrected by mutableStateOf<List<String>>(emptyList())

    /** Each line's own total is the truth (the bill editor takes either price and derives the other). */
    val subtotalSubunits: Long get() = items.sumOf { priceToSubunits(it.totalText) }

    val totalSubunits: Long
        get() =
            subtotalSubunits + priceToSubunits(taxText) + priceToSubunits(gratuityText) +
                priceToSubunits(otherChargesText) + priceToSubunits(tipText) - priceToSubunits(discountText)

    val unnamedPrice: Boolean
        get() = items.any { it.label.isBlank() && (it.totalText.isNotBlank() || it.eachText.isNotBlank()) }

    val hasItem: Boolean get() = items.any { it.label.trim().isNotEmpty() }

    /**
     * The repository's own total check, run on what Save would send. Without it a $0 bill passed the
     * screen and came back as "Couldn't save", which no retry could ever fix.
     */
    val totalProblem: BillTotalProblem?
        get() =
            billTotalProblem(
                items.map { priceToSubunits(it.totalText) },
                BillExtrasInput(
                    taxSubunits = priceToSubunits(taxText),
                    gratuitySubunits = priceToSubunits(gratuityText),
                    tipSubunits = priceToSubunits(tipText),
                    discountSubunits = priceToSubunits(discountText),
                    otherChargesSubunits = priceToSubunits(otherChargesText),
                ),
            )

    /**
     * A completed scan replaces the items + extras (never the shared name/participants). An [unchecked] first draft
     * counts as unverified until the full read settles it, so if the app is killed in between, the warning is
     * what comes back.
     */
    fun applyScan(scanned: EditBillState, unchecked: Boolean = false, corrected: List<String> = emptyList()) {
        items = scanned.items
        taxText = scanned.taxText
        gratuityText = scanned.gratuityText
        otherChargesText = scanned.otherChargesText
        tipText = scanned.tipText
        discountText = scanned.discountText
        showUnverifiedNotice = unchecked || !scanned.verified
        this.corrected = corrected
    }

    /** The named lines only, in the shape [EditBillSubmit] expects. */
    fun namedItems(): List<EditBillItemUi> = items.filter { it.label.trim().isNotEmpty() }

    /** What Save emits for a new bill: the named lines and every extra, with the shared header's fields. */
    fun submit(
        title: String,
        participantIds: Set<String>,
        payerUserId: String,
        expenseDate: String,
        next: BillNext,
    ): EditBillSubmit {
        require(!unnamedPrice) { "Name every priced item before saving" }
        return EditBillSubmit(
            title = title,
            items = namedItems(),
            taxSubunits = priceToSubunits(taxText),
            gratuitySubunits = priceToSubunits(gratuityText),
            otherChargesSubunits = priceToSubunits(otherChargesText),
            tipSubunits = priceToSubunits(tipText),
            discountSubunits = priceToSubunits(discountText),
            participantIds = participantIds,
            payerUserId = payerUserId,
            expenseDate = expenseDate,
            next = next,
        )
    }
}

@Composable
fun rememberItemizedBillState(): ItemizedBillState = remember { ItemizedBillState() }

/**
 * "By items": the unverified-receipt notice, the item editor rows, the bill extras and the derived total.
 * The receipt card that scans into it sits at the top of the editor, not here. Emits its rows straight into the caller's `Column`, so the caller's
 * arrangement still spaces them.
 */
@Composable
fun ItemizedExpenseBody(
    state: ItemizedBillState,
    currencyCode: String,
    attachedReceipts: List<PickedReceiptUi>,
    onRemoveAttachedReceipt: (Int) -> UndoRemoval?,
    onOpenAttachedReceipt: (Int) -> Unit,
    showErrors: Boolean,
    saving: Boolean,
    saveLabel: String,
    onSave: () -> Unit,
    errorModifier: Modifier = Modifier,
    // Add expense shows its receipt in the card at the top, so it leaves the strip out.
    showReceipts: Boolean = true,
    // A receipt read is running: the lines it finds replace the list when it finishes, so placeholder rows
    // stand in for them, and adding a line by hand waits, since the result would overwrite it.
    reading: Boolean = false,
    // The items are a first draft and the full read is still running.
    checking: Boolean = false,
    // Save was tapped while [checking]: it goes ahead by itself once the amounts are confirmed.
    savesWhenChecked: Boolean = false,
    noticeModifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    // Sits above the items it is talking about.
    when {
        checking -> Unit // the items header says so
        state.showUnverifiedNotice -> UnverifiedReceiptNotice(onDismiss = { state.showUnverifiedNotice = false }, noticeModifier)
        state.corrected.isNotEmpty() ->
            CorrectedReceiptNotice(state.corrected, onDismiss = { state.corrected = emptyList() }, noticeModifier)
    }
    if (showReceipts && attachedReceipts.isNotEmpty()) {
        PickedReceiptStrip(
            receipts = attachedReceipts,
            label = if (attachedReceipts.size == 1) "Receipt" else "Receipt pages",
            caption = "Saves with the bill.",
            onAddClick = null, // pages come from the scan above, so there is no second way to add one
            onRemoveReceipt = onRemoveAttachedReceipt,
            onOpenReceipt = onOpenAttachedReceipt,
        )
    }
    if (reading) {
        ItemsHeader(currencyCode)
        EvCard { repeat(2) { i -> ItemPlaceholderRow(showDivider = i > 0) } }
        return
    }
    ReceiptItems(state.items, currencyCode, onChange = { state.items = it }, showErrors = showErrors, checking = checking)
    val itemsHint =
        when {
            !showErrors -> null
            state.unnamedPrice -> "Give each priced item a name or remove its price"
            !state.hasItem -> "Add at least one item with a name"
            state.totalProblem == BillTotalProblem.NonPositiveTotal -> "Add a price so the bill comes to more than 0"
            state.totalProblem == BillTotalProblem.DiscountExceedsItems -> "The discount is more than the items add up to"
            else -> null
        }
    if (itemsHint != null) {
        Text(itemsHint, errorModifier, color = c.danger, fontSize = 13.5.sp)
    }
    ExtrasCard(
        totalSubunits = state.totalSubunits,
        currencyCode = currencyCode,
        taxText = state.taxText,
        onTax = { state.taxText = it },
        gratuityText = state.gratuityText,
        onGratuity = { state.gratuityText = it },
        otherChargesText = state.otherChargesText,
        onOtherCharges = { state.otherChargesText = it },
        tipText = state.tipText,
        onTip = { state.tipText = it },
        discountText = state.discountText,
        onDiscount = { state.discountText = it },
    )
    // Save right under the total — where you look when you're done (A4).
    EvButton(saveLabel, onSave, loading = saving || savesWhenChecked)
    if (savesWhenChecked) {
        Text("Saving once the amounts are checked", Modifier.fillMaxWidth(), color = c.ink2, fontSize = 14.5.sp, textAlign = TextAlign.Center)
    }
}

/** A grey stand-in for an item line while a receipt is being read. */
@Composable
private fun ItemPlaceholderRow(showDivider: Boolean) {
    val c = EvenlyTheme.colors
    val pulse = rememberInfiniteTransition(label = "itemPlaceholder")
    val alpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "itemPlaceholderAlpha",
    )
    Column {
        if (showDivider) Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp).alpha(alpha),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.fillMaxWidth(0.55f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(c.border))
            Box(Modifier.size(width = 48.dp, height = 12.dp).clip(RoundedCornerShape(6.dp)).background(c.border))
        }
    }
}

@Composable
internal fun ItemsHeader(currency: String, checking: Boolean = false) {
    val c = EvenlyTheme.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Items", Modifier.weight(1f), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        // In this line, not above it: a row of its own would move the items under a finger when the check ends.
        if (checking) {
            EvSpinner(Modifier.padding(end = 8.dp), color = c.blueText, size = 14.dp)
            Text("Double-checking prices", color = c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
        } else {
            Text("Prices in $currency", color = c.ink, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** All prices keep their own line. Adjacent labels take the remaining width and wrap. */
@Composable
internal fun ReceiptPriceText(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 16.sp,
    color: Color = EvenlyTheme.colors.ink,
    weight: FontWeight = FontWeight.SemiBold,
) {
    Text(
        text, modifier, color = color, fontFamily = EvenlyTheme.monoFamily, fontWeight = weight,
        maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = size),
    )
}
