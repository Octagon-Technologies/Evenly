package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvUndoToast
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** Retain holes in numbered slots. An empty serving has no stored row. */
internal fun ClaimItemUi.editableServings(): List<Set<String>> {
    val slots = MutableList(quantity) { emptySet<String>() }
    val remaining = mutableListOf<AssignRowUi>()
    for (row in rows) {
        val index = row.portionId?.substringAfter("${id}__slot", "")?.toIntOrNull()
        if (index != null && index in slots.indices && row.quantity == 1 && slots[index].isEmpty()) {
            slots[index] = row.memberIds.toSet()
        } else {
            remaining += row
        }
    }
    if (remaining.size == rows.size) return servingSlots()
    val other = copy(rows = remaining).servingSlots().iterator()
    return slots.map { it.ifEmpty { other.next() } }
}

internal fun List<Set<String>>.firstEmptyServing(): Int? = indexOfFirst { it.isEmpty() }.takeIf { it >= 0 }

/**
 * Keep a local draft until the sheet closes. Done, outside taps, swipe and Back share one save path. A line
 * with more servings assigned than the bill has shows repairs instead, and each of those saves at once.
 */
@Composable
internal fun ServingsSheet(
    item: ClaimItemUi,
    participants: List<ClaimParticipantUi>,
    currency: String,
    onSetServings: (opened: ClaimItemUi, servings: List<List<String>>) -> Unit,
    onDismiss: () -> Unit,
    onTakeOff: (Int) -> Unit,
    onRestoreQuantity: () -> Unit,
    undoMessage: String?,
    onUndo: () -> Unit,
    notice: String?,
) {
    val c = EvenlyTheme.colors
    val over = item.leftQty < 0
    // The line as this draft opened it, so a save can tell when someone else changed the picks meanwhile.
    val opened = remember(item.id, item.quantity, over) { item }
    val initial = remember(opened) { opened.editableServings() }
    var slots by remember(opened) { mutableStateOf(initial) }
    var expanded by remember(opened) { mutableStateOf(initial.firstEmptyServing()) }
    var closing by remember { mutableStateOf(false) }
    EvSheetScaffold(
        dimBackground = true,
        dismissRequested = closing,
        onDismiss = {
            // Repairs save as they are tapped; only the draft is written here.
            if (!over && slots != initial) onSetServings(opened, slots.map { it.toList() })
            onDismiss()
        },
    ) {
        val each = receiptEach(item.lineTotalSubunits, item.quantity, currency)
        val total = "$currency ${receiptPrice(item.lineTotalSubunits, currency)}"
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            val stacked = maxWidth < (160 + total.length * 11).dp * LocalDensity.current.fontScale
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.label, color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    ReceiptPriceText(total, size = 18.sp)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.label, Modifier.weight(1f), color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    ReceiptPriceText(total, size = 18.sp)
                }
            }
        }
        ReceiptPriceText("${item.quantity} × $currency $each", Modifier.padding(top = 4.dp), size = 13.sp, color = c.ink2)
        if (over) ServingWarning(item.overMessage, modifier = Modifier.padding(top = 12.dp))
        Text("Who had each serving?", Modifier.padding(top = 16.dp, bottom = 12.dp),
            color = c.ink2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)

        val list = rememberLazyListState(initialFirstVisibleItemIndex = expanded ?: 0)
        LaunchedEffect(expanded) {
            val index = expanded ?: return@LaunchedEffect
            val info = list.layoutInfo
            val row = info.visibleItemsInfo.firstOrNull { it.index == index }
            if (row == null || row.offset < 0 || row.offset + row.size > info.viewportEndOffset) {
                list.animateScrollToItem(index)
            }
        }
        LazyColumn(
            Modifier.weight(1f, fill = false).fillMaxWidth(),
            state = list,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (over) {
                itemsIndexed(item.servingSlots()) { index, members ->
                    RepairServingRow(index, members, participants) { onTakeOff(index) }
                }
                item {
                    RestoreQuantityOption(item, currency, onRestoreQuantity)
                }
            } else itemsIndexed(slots) { index, members ->
                ServingCard(
                    index = index,
                    members = members,
                    participants = participants,
                    expanded = expanded == index,
                    // Someone already has part of this line, so an empty serving is one the bill gained.
                    isNew = initial[index].isEmpty() && initial.any { it.isNotEmpty() },
                    onOpen = { expanded = if (expanded == index) null else index },
                    onPick = { id ->
                        val next = slots.toMutableList()
                        next[index] = if (id in members) members - id else members + id
                        slots = next
                        expanded = if (next[index].isEmpty()) index else next.firstEmptyServing()
                    },
                )
            }
        }
        if (notice != null) Text(notice, color = c.warning, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        if (undoMessage != null) EvUndoToast(undoMessage, onUndo, Modifier.padding(top = 10.dp))
        EvButton("Done", { closing = true }, modifier = Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun ServingCard(
    index: Int,
    members: Set<String>,
    participants: List<ClaimParticipantUi>,
    expanded: Boolean,
    isNew: Boolean,
    onOpen: () -> Unit,
    onPick: (String) -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(14.dp)
    val selected = participants.filter { it.userId in members }
    Column(
        Modifier.fillMaxWidth().clip(shape).border(1.dp, if (expanded) c.blueText else c.border, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 58.dp).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Serving ${index + 1}", Modifier.weight(1f), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (members.isEmpty()) {
                if (!expanded) {
                    if (isNew) Text("New", color = c.blueText, fontSize = 11.sp)
                    Text("Choose", color = c.blueText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                selected.singleOrNull()?.let { EvAvatar(it.label(), me = it.isMe, size = AvatarSize.Xs) }
                Text(
                    members.joinToString(", ") { id -> selected.firstOrNull { it.userId == id }?.label() ?: "Someone" },
                    Modifier.weight(1f, fill = false), color = c.ink, fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End,
                )
            }
        }
        if (expanded) {
            AssignmentChips(participants, members, onPick, Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
        }
    }
}


/** The other way out of too many servings: the bill's quantity was right before it was lowered. */
@Composable
private fun RestoreQuantityOption(
    item: ClaimItemUi,
    currency: String,
    onRestoreQuantity: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Or", color = c.ink2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Column(
            Modifier.fillMaxWidth().clip(shape).border(1.dp, c.border, shape).clickable(onClick = onRestoreQuantity).padding(12.dp),
        ) {
            Text("Make it ${item.assignedQty} servings again", color = c.blueText, fontWeight = FontWeight.SemiBold)
            Text(
                "$currency ${receiptEach(item.lineTotalSubunits, item.assignedQty, currency)} each",
                color = c.ink2,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun RepairServingRow(
    index: Int,
    members: Set<String>,
    participants: List<ClaimParticipantUi>,
    onTakeOff: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val people = members.map { id -> participants.firstOrNull { it.userId == id } ?: ClaimParticipantUi(id, "Someone", false) }
        .sortedBy { it.isMe }
    val names = people.joinToString(" + ") { it.label() }
    Row(
        Modifier.fillMaxWidth().border(1.dp, c.border, RoundedCornerShape(12.dp)).padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Serving ${index + 1}", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            people.forEach { EvAvatar(it.label(), me = it.isMe, size = AvatarSize.Xs) }
            Text(names, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
        }
        Box(
            Modifier.size(40.dp).clip(CircleShape).border(1.dp, c.border, CircleShape).clickable(onClick = onTakeOff),
            contentAlignment = Alignment.Center,
        ) {
            EvIcon(EvIcons.Minus, contentDescription = "Take off $names", size = 18.dp, tint = c.ink2)
        }
    }
}

@Composable
internal fun ServingWarning(message: String, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val c = EvenlyTheme.colors
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(c.warningTint)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        EvIcon(EvIcons.Alert, size = 16.dp, tint = c.warning)
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f)) {
            val style = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = c.ink)
            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
            val withFix = androidx.compose.ui.text.buildAnnotatedString {
                append(message)
                append("  ")
                pushStyle(androidx.compose.ui.text.SpanStyle(color = c.blueText, fontWeight = FontWeight.SemiBold))
                append("Fix")
                pop()
            }
            val fits = onClick != null && !measurer.measure(
                withFix, style = style, maxLines = 2, constraints = androidx.compose.ui.unit.Constraints(maxWidth = constraints.maxWidth),
            ).hasVisualOverflow
            Text(if (fits) withFix else androidx.compose.ui.text.AnnotatedString(message), style = style, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
