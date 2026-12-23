package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvSheetScaffold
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

/** Keep a local draft until the sheet closes. Done, outside taps, swipe and Back share one save path. */
@Composable
internal fun ServingsSheet(
    item: ClaimItemUi,
    participants: List<ClaimParticipantUi>,
    currency: String,
    onSetServings: (List<List<String>>) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val initial = remember(item.id, item.quantity) { item.editableServings() }
    var slots by remember(item.id, initial) { mutableStateOf(initial) }
    var expanded by remember(item.id, initial) { mutableStateOf(initial.firstEmptyServing()) }
    var closing by remember { mutableStateOf(false) }
    EvSheetScaffold(
        dimBackground = true,
        dismissRequested = closing,
        onDismiss = {
            if (slots != initial) onSetServings(slots.map { it.toList() })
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
            itemsIndexed(slots) { index, members ->
                ServingCard(
                    index = index,
                    members = members,
                    participants = participants,
                    expanded = expanded == index,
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
        EvButton("Done", { closing = true }, modifier = Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun ServingCard(
    index: Int,
    members: Set<String>,
    participants: List<ClaimParticipantUi>,
    expanded: Boolean,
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
                if (!expanded) Text("Choose", color = c.blueText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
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
