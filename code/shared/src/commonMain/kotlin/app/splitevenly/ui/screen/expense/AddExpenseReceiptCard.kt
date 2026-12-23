package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.expenseDateShortLabel
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.platform.PickSource
import app.splitevenly.ui.components.clickableClearingFocus
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.bill.ItemizedBillState
import app.splitevenly.ui.screen.bill.priceToSubunits
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.delay

/** Where the receipt quick read stands. Driven by the route, rendered by the editor. */
sealed interface ReceiptReadUi {
    /** No read in progress or done (no receipt, or reading isn't available). */
    data object None : ReceiptReadUi

    /** [suggestedTitle] is the fixed-table name ("Lunch at Sweetgreen"), worked out by the route. */
    data class Read(val summary: ReceiptSummary, val suggestedTitle: String?) : ReceiptReadUi

    data object Unreadable : ReceiptReadUi
}

/** What the slim receipt row says once a receipt is attached. */
internal data class ReceiptRowText(val headline: String, val caption: String?)

/**
 * The receipt card at the top of Add expense (card 1A, `design/brainstorm/unified-add-expense.html`). Empty,
 * it is an outlined card whose three sources open the camera, photos or files in one tap. Once a receipt is
 * attached it shrinks to a slim row (thumbnail, what was read, Replace, ✕). Removing is instant with an Undo
 * row. [promise] is false on an edit, where no read runs, so the card must not promise to fill anything in.
 *
 * The centered reading card owns progress and cancellation; this row shows the committed receipt.
 */
@Composable
internal fun AddExpenseReceiptCard(
    receipt: PickedReceiptUi?,
    pageCount: Int,
    text: ReceiptRowText,
    promise: Boolean,
    onSource: (PickSource) -> Unit,
    onRemove: () -> UndoRemoval,
    onOpen: () -> Unit,
    onReplace: (() -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    var undo by remember { mutableStateOf<UndoRemoval?>(null) }
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(RECEIPT_UNDO_MS)
            undo = null
        }
    }
    val shape = RoundedCornerShape(14.dp)
    when {
        undo != null ->
            Row(
                Modifier.fillMaxWidth().clip(shape).border(1.dp, c.border, shape).padding(start = 14.dp, end = 4.dp)
                    .heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Receipt removed", color = c.ink2, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Text(
                    "Undo",
                    color = c.blueText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier =
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                            undo?.invoke()
                            undo = null
                        }.padding(horizontal = 8.dp, vertical = 10.dp),
                )
            }

        receipt == null -> EmptyReceiptCard(promise, onSource)

        else ->
            Row(
                Modifier.fillMaxWidth().clip(shape).background(c.page)
                    .border(1.dp, c.border, shape)
                    .clickable(onClick = onOpen)
                    .padding(start = 9.dp, top = 9.dp, bottom = 9.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReceiptRowMark(pageCount)
                Column(Modifier.weight(1f)) {
                    Text(
                        text.headline,
                        color = c.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val caption = listOfNotNull(text.caption, "$pageCount pages".takeIf { pageCount > 1 }).joinToString(" · ")
                    if (caption.isNotEmpty()) Text(caption, color = c.ink3, fontSize = 12.sp, lineHeight = 16.sp)
                }
                if (onReplace != null) {
                    Text(
                        "Replace",
                        color = c.blueText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier =
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onReplace)
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                    )
                }
                if (receipt.removable) {
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).clickable {
                            undo = onRemove()
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        EvIcon(
                            EvIcons.Close,
                            size = 16.dp,
                            tint = c.ink3,
                            contentDescription = "Remove receipt",
                        )
                    }
                }
            }
    }
}

/** Card 1A: outlined in blue so it stands out from the white fields below without shouting. */
@Composable
private fun EmptyReceiptCard(
    promise: Boolean,
    onSource: (PickSource) -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(c.page).border(1.5.dp, c.blue, shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(c.blue), contentAlignment = Alignment.Center) {
                EvIcon(EvIcons.Receipt, size = 21.dp, tint = c.onAccent)
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(if (promise) "Scan a receipt" else "Add a receipt", color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                if (promise) FillsInPill()
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SourceTile(Modifier.weight(1f), PickSource.Camera, "Camera") { onSource(PickSource.Camera) }
            SourceTile(Modifier.weight(1f), PickSource.Photos, "Photos") { onSource(PickSource.Photos) }
            SourceTile(Modifier.weight(1f), PickSource.Files, "File") { onSource(PickSource.Files) }
        }
    }
}

/** The ✦ "Fills this in for you" pill: the one place the card says what a scan does, in a tint, not a banner. */
@Composable
private fun FillsInPill() {
    val c = EvenlyTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(99.dp)).background(c.blueTint).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        EvIcon(EvIcons.Sparkle, size = 11.dp, tint = c.blueText)
        Text("Fills this in for you", color = c.blueText, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SourceTile(
    modifier: Modifier,
    source: PickSource,
    label: String,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier.clip(shape).background(c.surface).border(1.dp, c.border, shape).clickableClearingFocus(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ReceiptSourceIcon(source)
        Text(label, color = c.ink2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, textAlign = TextAlign.Center)
    }
}

/**
 * The slim row's words. A read receipt leads with who was paid and when ("Uber · Nov 24, 11:42 PM"); the
 * caption is the item count in By items and "Receipt read" otherwise. No line says which split was picked:
 * the highlighted tile is the answer.
 */
internal fun receiptRowText(
    remote: Boolean,
    read: ReceiptReadUi,
    merchant: String?,
    printedDate: String?,
    printedTime: String?,
    itemsLine: String?,
): ReceiptRowText {
    if (remote) return ReceiptRowText("Receipt attached", "Saved with the expense.")
    val when_ = listOfNotNull(printedDate?.let(::expenseDateShortLabel), printedTime?.let(::clockLabel)).joinToString(", ")
    val headline = listOfNotNull(merchant, when_.ifBlank { null }).joinToString(" · ").ifBlank { null }
    return when {
        itemsLine != null -> ReceiptRowText(headline ?: "Receipt", itemsLine)
        read is ReceiptReadUi.Read -> ReceiptRowText(headline ?: read.suggestedTitle ?: "Receipt", "Receipt read")
        read == ReceiptReadUi.Unreadable -> ReceiptRowText("Receipt attached", "Unable to read receipt. You can fill in the details manually.")
        headline != null -> ReceiptRowText(headline, "Receipt read")
        else -> ReceiptRowText("Receipt attached", "Uploads when you save.")
    }
}

/** "23:42" → "11:42 PM". Anything that isn't HH:MM comes back as printed. */
internal fun clockLabel(hhmm: String): String {
    val parts = hhmm.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull() ?: return hhmm
    val m = parts.getOrNull(1)?.take(2) ?: return hhmm
    if (h !in 0..23) return hhmm
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "$h12:$m ${if (h < 12) "AM" else "PM"}"
}

/** "6 items · $96.40 with tax & tip": what the item scan found, for the receipt row in By items. */
internal fun itemsLine(
    state: ItemizedBillState,
    currency: String,
): String {
    val n = state.namedItems().size
    val extras =
        listOfNotNull(
            "tax".takeIf { priceToSubunits(state.taxText) + priceToSubunits(state.otherChargesText) > 0 },
            "tip".takeIf { priceToSubunits(state.tipText) + priceToSubunits(state.gratuityText) > 0 },
        )
    val with = if (extras.isEmpty()) "" else " with " + extras.joinToString(" & ")
    return "$n ${if (n == 1) "item" else "items"} · ${moneySubunits(state.totalSubunits, currency)}$with"
}

/**
 * The editor's receipt slot. An edit with several saved receipts keeps the plain strip; otherwise it is the
 * one card. Removing from the card drops every page the row stands for (a multi-page scan is one receipt),
 * and its Undo brings them all back.
 */
@Composable
internal fun EditorReceiptSection(
    editing: Boolean,
    rowReceipts: List<PickedReceiptUi>,
    receipts: List<PickedReceiptUi>,
    attachedReceipts: List<PickedReceiptUi>,
    text: ReceiptRowText,
    onSource: (PickSource) -> Unit,
    onAddMore: () -> Unit,
    onRemoveReceipt: (Int) -> UndoRemoval,
    onRemoveAttachedReceipt: (Int) -> UndoRemoval,
    onOpen: (Int) -> Unit,
    onReplace: (() -> Unit)? = null,
) {
    if (editing && rowReceipts.isNotEmpty()) {
        PickedReceiptStrip(
            receipts = receipts,
            label = "Receipt",
            caption = "Uploads when you save.",
            onAddClick = onAddMore,
            onRemoveReceipt = onRemoveReceipt,
            onOpenReceipt = onOpen,
        )
        return
    }
    AddExpenseReceiptCard(
        receipt = rowReceipts.firstOrNull(),
        pageCount = rowReceipts.size,
        text = text,
        promise = !editing,
        onSource = onSource,
        onRemove = {
            val undos =
                if (!editing && attachedReceipts.isNotEmpty()) {
                    attachedReceipts.indices.reversed().map(onRemoveAttachedReceipt) +
                        receipts.indices.reversed().map(onRemoveReceipt)
                } else {
                    receipts.indices.reversed().map(onRemoveReceipt)
                }
            val undoAll: UndoRemoval = { undos.reversed().forEach { it() } }
            undoAll
        },
        onOpen = { onOpen(0) },
        onReplace = onReplace.takeIf { !editing },
    )
}
