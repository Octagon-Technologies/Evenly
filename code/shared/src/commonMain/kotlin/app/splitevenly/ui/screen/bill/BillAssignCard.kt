package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke

internal fun ClaimParticipantUi.label() = if (isMe) "You" else capitalizeName(name)

internal fun ClaimItemUi.assigneeLine(): String {
    val names = rows.flatMap { it.memberIds.zip(it.memberNames) }.distinctBy { it.first }
        .map { it.second }.sortedBy { it == "You" }
    return when {
        status == ItemStatus.OVERCLAIMED -> names.joinToString(" + ")
        quantity > 1 && status != ItemStatus.RESOLVED -> "$assignedQty of $quantity servings"
        names.isEmpty() -> "Needs someone"
        quantity > 1 -> names.joinToString(", ")
        names.size == 1 -> names.single()
        else -> "Split: ${names.dropLast(1).joinToString(", ")} and ${names.last()}"
    }
}

@Composable
internal fun AccordionCard(
    item: ClaimItemUi,
    open: Boolean,
    participants: List<ClaimParticipantUi>,
    currency: String,
    onHeaderClick: () -> Unit,
    onToggle: (userId: String) -> Unit,
    onAddPerson: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    val complete = item.status == ItemStatus.RESOLVED
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(c.page)
            .border(if (open) 2.dp else 1.dp, if (open) c.blue else c.border, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onHeaderClick).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NumberMark(item.number, complete)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.label, color = c.ink, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (open && item.assignedMemberIds.isEmpty()) "Tap everyone who had it" else item.assigneeLine(),
                    color = c.ink2,
                    fontSize = 14.5.sp,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                ReceiptPriceText(receiptPrice(item.lineTotalSubunits, currency))
                if (item.quantity > 1) {
                    val each = receiptEach(item.lineTotalSubunits, item.quantity, currency)
                    ReceiptPriceText("${item.quantity} × $each", size = 14.5.sp, color = c.ink2, weight = FontWeight.Medium)
                }
            }
        }
        if (item.status == ItemStatus.OVERCLAIMED) {
            ServingWarning(item.overMessage, onHeaderClick, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp))
        }
        if (open) {
            AssignmentChips(
                participants, item.assignedMemberIds, onToggle,
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                onAddPerson,
            )
        }
    }
}

/** Unlike a fixed-height chip, a long display name can take another line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssignmentChips(
    people: List<ClaimParticipantUi>,
    checked: Set<String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    onAddPerson: (() -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        people.sortedByDescending { it.isMe }.forEach { person ->
            val on = person.userId in checked
            Row(
                Modifier.clip(RoundedCornerShape(20.dp))
                    .background(if (on) c.blue else c.page)
                    .border(1.dp, if (on) c.blue else c.borderStrong, RoundedCornerShape(20.dp))
                    .semantics { selected = on }
                    .clickable { onPick(person.userId) }.heightIn(min = 40.dp)
                    .padding(start = 5.dp, end = 11.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EvAvatar(person.label(), me = person.isMe, size = AvatarSize.Xs)
                Text(person.label(), color = if (on) c.onAccent else c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
        }
        if (onAddPerson != null) {
            Row(
                Modifier.clip(CircleShape).clickable(onClick = onAddPerson)
                    .drawBehind {
                        val stroke = 1.2.dp.toPx()
                        drawRoundRect(
                            color = c.blueText.copy(alpha = 0.55f),
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = Size(size.width - stroke, size.height - stroke),
                            cornerRadius = CornerRadius(size.height / 2),
                            style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
                        )
                    }.heightIn(min = 40.dp).padding(start = 10.dp, end = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                EvIcon(EvIcons.Plus, size = 15.dp, tint = c.blueText)
                Text("Add someone", color = c.blueText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun NumberMark(number: Int, complete: Boolean) {
    val c = EvenlyTheme.colors
    Box(
        Modifier.size(26.dp).clip(CircleShape).background(if (complete) c.blue else c.page)
            .border(1.dp, if (complete) c.blue else c.borderStrong, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (complete) EvIcon(EvIcons.Check, size = 14.dp, tint = c.onAccent)
        else Text("$number", color = c.ink2, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = EvenlyTheme.monoFamily)
    }
}
