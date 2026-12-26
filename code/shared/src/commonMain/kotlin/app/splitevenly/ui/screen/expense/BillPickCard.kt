package app.splitevenly.ui.screen.expense

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.expense.UnresolvedLine
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvProgress
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** Live item state for the bill's picking card. */
data class BillPickUi(
    val itemCount: Int,
    val resolvedCount: Int,
    val mePicked: Boolean,
    val unresolved: List<UnresolvedLine> = emptyList(),
    val everyoneDone: Boolean = false,
) {
    val repairs get() = unresolved.filter { it.status == ItemStatus.OVERCLAIMED }
    val open get() = unresolved.filterNot { it.status == ItemStatus.OVERCLAIMED }
    val needsAttention get() = itemCount == 0 || resolvedCount < itemCount
    val heading get() = when {
        itemCount == 0 -> "No items on this bill"
        repairs.size == 1 -> "${repairs.first().label} needs fixing"
        repairs.size > 1 -> "${repairs.size} items need fixing"
        open.size == 1 -> "1 item still needs someone"
        open.isNotEmpty() -> "${open.size} items still need someone"
        else -> "All $itemCount items assigned"
    }
}

/**
 * What still needs someone, and the way in to fix it. The bill's link lives behind the top bar's share icon,
 * so a long bill's card stays short.
 */
@Composable
internal fun BillPickCard(
    pick: BillPickUi,
    onPick: () -> Unit,
    onAssign: (String) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    var expanded by remember { mutableStateOf(false) }
    val tint = when {
        pick.repairs.isNotEmpty() -> c.danger
        !pick.needsAttention -> c.settled
        else -> c.blueText
    }
    EvCard(modifier.fillMaxWidth(), padded = true) {
        Text("Who ordered what", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(pick.heading, Modifier.padding(top = 4.dp), color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (pick.itemCount == 0) {
            EvButton("Add items", onAdd, Modifier.padding(top = 12.dp), variant = ButtonVariant.Secondary)
            return@EvCard
        }
        if (pick.repairs.isEmpty()) {
            Box(Modifier.padding(top = 9.dp)) {
                EvProgress(pick.resolvedCount.toFloat() / pick.itemCount, fill = if (pick.needsAttention) c.blue else c.settled)
            }
        } else if (pick.open.isNotEmpty()) {
            Text(
                if (pick.open.size == 1) "1 item still needs someone" else "${pick.open.size} items still need someone",
                Modifier.padding(top = 4.dp), color = c.ink2, fontSize = 14.5.sp,
            )
        }
        val rows = pick.repairs + pick.open
        // One hidden row would take the same space as the control that reveals it.
        val always = if (rows.size > SHOWN_ROWS + 1) SHOWN_ROWS else rows.size
        Column(Modifier.padding(top = 6.dp)) {
            rows.take(always).forEach { PickRow(it, onAssign) }
            if (always < rows.size) {
                AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Column { rows.drop(always).forEach { PickRow(it, onAssign) } }
                }
                MoreRows(rows.size - always, expanded) { expanded = !expanded }
            }
        }
        if (rows.isEmpty() && pick.everyoneDone) {
            Text("Everyone has picked", Modifier.padding(top = 4.dp), color = c.ink2, fontSize = 13.5.sp)
        }
        EvButton("Change picks", onPick, Modifier.padding(top = 8.dp), variant = ButtonVariant.Secondary)
    }
}

@Composable
private fun PickRow(line: UnresolvedLine, onAssign: (String) -> Unit) {
    val c = EvenlyTheme.colors
    val repair = line.status == ItemStatus.OVERCLAIMED
    val note = when {
        repair -> "Too many servings assigned"
        line.assignedUnits > 0 -> "${line.quantity - line.assignedUnits} of ${line.quantity} servings left"
        else -> null
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(line.label, color = c.ink, fontSize = 15.sp)
            if (note != null) Text(note, color = if (repair) c.danger else c.ink2, fontSize = 13.5.sp)
        }
        EvButton(if (repair) "Fix it" else "Assign", { onAssign(line.itemId) },
            variant = ButtonVariant.Tonal, small = true, fillMaxWidth = false)
    }
}

@Composable
private fun MoreRows(hidden: Int, expanded: Boolean, onClick: () -> Unit) {
    val c = EvenlyTheme.colors
    val turn by animateFloatAsState(if (expanded) 180f else 0f, label = "moreItemsArrow")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (expanded) "Show less" else "$hidden more", color = c.blueText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        EvIcon(EvIcons.ChevD, size = 16.dp, tint = c.blueText, modifier = Modifier.rotate(turn))
    }
}

private const val SHOWN_ROWS = 3
