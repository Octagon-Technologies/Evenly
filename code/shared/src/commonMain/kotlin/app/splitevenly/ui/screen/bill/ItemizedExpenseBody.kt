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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.topHairline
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.clickableClearingFocus
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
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

    /** A completed scan replaces the items + extras (never the shared name/participants). */
    fun applyScan(scanned: EditBillState) {
        items = scanned.items
        taxText = scanned.taxText
        gratuityText = scanned.gratuityText
        otherChargesText = scanned.otherChargesText
        tipText = scanned.tipText
        discountText = scanned.discountText
        showUnverifiedNotice = !scanned.verified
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
    onRemoveAttachedReceipt: (Int) -> UndoRemoval,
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
) {
    val c = EvenlyTheme.colors
    // Sits above the items it is talking about.
    if (state.showUnverifiedNotice) {
        UnverifiedReceiptNotice(onDismiss = { state.showUnverifiedNotice = false })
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
    ReceiptItems(state.items, currencyCode, onChange = { state.items = it }, showErrors = showErrors)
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
        Text(itemsHint, errorModifier, color = c.danger, fontSize = 12.sp)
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
    EvButton(saveLabel, onSave, loading = saving)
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
private fun ItemsHeader(currency: String) {
    val c = EvenlyTheme.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Items", Modifier.weight(1f), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Prices in $currency", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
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

/** Only a blank starter row opens automatically. Opening another line never commits a rounded price. */
@Composable
internal fun ReceiptItems(
    items: List<EditBillItemUi>,
    currency: String,
    onChange: (List<EditBillItemUi>) -> Unit,
    showErrors: Boolean,
    requirePrice: Boolean = false,
) {
    val c = EvenlyTheme.colors
    var open by remember { mutableStateOf(if (items.singleOrNull()?.isUntouched() == true) 0 else -1) }
    var focusNew by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ItemsHeader(currency)
        if (items.isNotEmpty()) EvCard(Modifier.fillMaxWidth()) {
            items.forEachIndexed { index, item ->
                val hint = when {
                    item.isUntouched() || item.isComplete() -> null
                    item.label.isBlank() -> "This item needs a name"
                    requirePrice -> "Add a price"
                    else -> null
                }
                if (index == open) {
                    key(index) {
                        ItemEditorRow(
                            item, currency, hint, showErrors, focusNew,
                            onChange = { updated -> onChange(items.toMutableList().also { it[index] = updated }) },
                            onRemove = {
                                open = -1
                                onChange(items.filterIndexed { i, _ -> i != index })
                            },
                        )
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth()
                            .then(if (index > 0) Modifier.topHairline(c.border) else Modifier)
                            .clickableClearingFocus {
                                focusNew = false
                                open = index
                            }.heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 13.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "${item.quantity}×", Modifier.background(c.surface, RoundedCornerShape(6.dp))
                                .border(1.dp, c.border, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 3.dp),
                            color = c.ink2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(item.label.ifBlank { "Item" }, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            if (item.quantity > 1) {
                                val each = receiptEach(priceToSubunits(item.totalText), item.quantity, currency)
                                ReceiptPriceText("$each each", size = 13.sp, color = c.ink2, weight = FontWeight.Normal)
                            }
                            if (hint != null) Text(hint, color = if (showErrors) c.danger else c.ink2, fontSize = 12.sp)
                        }
                        ReceiptPriceText(receiptPrice(priceToSubunits(item.totalText), currency))
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .clickableClearingFocus {
                    focusNew = true
                    open = items.size
                    onChange(items + editBillItemUi(null, "", 1, 0L))
                }.heightIn(min = 44.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EvIcon(EvIcons.Plus, size = 17.dp, tint = c.blueText)
            Text("Add an item", color = c.blueText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ItemEditorRow(
    item: EditBillItemUi,
    currency: String,
    hint: String?,
    showErrors: Boolean,
    focusNew: Boolean,
    onChange: (EditBillItemUi) -> Unit,
    onRemove: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusNew) focus.requestFocus() }
    Column(
        Modifier.fillMaxWidth().border(2.dp, c.blue, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EvTextField(
                item.label, { onChange(item.copy(label = it)) },
                placeholder = "Item", modifier = Modifier.weight(1f).focusRequester(focus), minHeight = 50.dp,
            )
            EvIconButton(EvIcons.Trash, onRemove, tint = c.ink2, size = 18.dp)
        }
        if (hint != null) Text(hint, color = if (showErrors) c.danger else c.ink2, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Quantity", Modifier.weight(1f), color = c.ink2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            QtyField(item.quantity) { onChange(item.withQuantity(it)) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val total = if (item.quantity == 1) "Total" else "Total for ${item.quantity}"
            val eachField: @Composable (Modifier) -> Unit = { modifier ->
                val each = receiptEach(priceToSubunits(item.totalText), item.quantity, currency)
                LabeledPriceField("Each", item.eachText, item.driver == PriceDriver.EACH, currency, modifier,
                    preview = each, onChange = { onChange(item.withEach(it)) })
            }
            val totalField: @Composable (Modifier) -> Unit = { modifier ->
                LabeledPriceField(total, item.totalText, item.driver == PriceDriver.TOTAL, currency, modifier,
                    onChange = { onChange(item.withTotal(it)) })
            }
            if (maxWidth < 252.dp * LocalDensity.current.fontScale) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    eachField(Modifier.fillMaxWidth())
                    totalField(Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                    eachField(Modifier.weight(1f))
                    totalField(Modifier.weight(1f))
                }
            }
        }
    }
}
