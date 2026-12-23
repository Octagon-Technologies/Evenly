package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.expense.UnresolvedLine
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvProgress
import app.splitevenly.ui.theme.EvenlyTheme

/** Live item and link state for the bill's picking card. */
data class BillPickUi(
    val itemCount: Int,
    val resolvedCount: Int,
    val mePicked: Boolean,
    val unresolved: List<UnresolvedLine> = emptyList(),
    val everyoneDone: Boolean = false,
    val url: String? = null,
    val loadingLink: Boolean = false,
    val notice: String? = null,
    val onRetry: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onQr: () -> Unit = {},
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
    EvCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Who ordered what", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(pick.heading, color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (pick.itemCount > 0 && pick.repairs.isEmpty()) {
                EvProgress(pick.resolvedCount.toFloat() / pick.itemCount, fill = if (pick.needsAttention) c.blue else c.settled)
            }
            if (pick.repairs.isNotEmpty() && pick.open.isNotEmpty()) {
                Text(if (pick.open.size == 1) "1 item still needs someone" else "${pick.open.size} items still need someone", color = c.ink2, fontSize = 13.sp)
            }
            if (pick.itemCount == 0) {
                EvButton("Add items", onAdd, variant = ButtonVariant.Secondary)
            } else {
                val rows = pick.repairs + pick.open
                val shown = if (!expanded && rows.size > 4) rows.take(3) else rows
                shown.forEach { line ->
                    val repair = line in pick.repairs
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(line.label, color = c.ink, fontSize = 14.sp)
                            Text(
                                when {
                                    repair -> "Too many servings assigned"
                                    line.assignedUnits == 0 -> "No one yet"
                                    else -> "${line.quantity - line.assignedUnits} of ${line.quantity} servings left"
                                }, color = if (repair) c.danger else c.ink2, fontSize = 12.sp,
                            )
                        }
                        EvButton(if (repair) "Fix it" else "Assign", { onAssign(line.itemId) },
                            variant = ButtonVariant.Tonal, small = true, fillMaxWidth = false)
                    }
                }
                if (shown.size < rows.size) Text("+${rows.size - shown.size} more", color = c.blueText,
                    modifier = Modifier.clickable { expanded = true }.padding(4.dp))
                if (rows.isEmpty()) {
                    if (pick.everyoneDone) Text("Everyone has picked", color = c.ink2, fontSize = 12.sp)
                    EvButton("Change picks", onPick, variant = ButtonVariant.Secondary)
                } else if (pick.open.isNotEmpty()) {
                    Text("Friends can pick them from the link. No app needed.", color = c.ink2, fontSize = 12.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(pick.url ?: if (pick.loadingLink) "Making your link…" else "Your link needs a connection",
                        color = c.ink2, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1,
                        softWrap = false, overflow = TextOverflow.Ellipsis)
                    if (pick.url != null) EvButton("Copy", pick.onCopy, variant = ButtonVariant.Secondary, small = true, fillMaxWidth = false)
                    else if (!pick.loadingLink) EvButton("Try again", pick.onRetry, variant = ButtonVariant.Secondary, small = true, fillMaxWidth = false)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EvButton("Share", pick.onShare, modifier = Modifier.weight(1f), small = true)
                    EvButton("QR code", pick.onQr, modifier = Modifier.weight(1f), variant = ButtonVariant.Secondary, small = true)
                }
                pick.notice?.let { Text(it, color = c.ink2, fontSize = 12.sp) }
                if (rows.isNotEmpty()) Text("Change picks", color = c.blueText, modifier = Modifier.clickable(onClick = onPick))
            }
        }
    }
}
