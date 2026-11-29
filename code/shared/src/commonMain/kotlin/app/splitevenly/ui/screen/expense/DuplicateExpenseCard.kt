package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.DuplicateCandidate
import app.splitevenly.domain.expense.ReceiptFingerprint
import app.splitevenly.domain.expense.trustedReceiptDate
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.ui.screen.bill.EditBillState
import app.splitevenly.domain.expense.expenseDateChipLabel
import app.splitevenly.ui.components.clickableClearingFocus
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * "This expense seems like a duplicate" (W4, mock frame 3c): the matching expense's title and total, then
 * its date and payer as chips so the match reads at a glance. "Add anyway" sits left and quiet, "Open that
 * one" right and blue. The card only warns; Save stays live either way. "Open that one" leaves the editor
 * (the route replaces it with that expense), since it means this one is not being added.
 */
@Composable
internal fun DuplicateExpenseCard(
    match: DuplicateCandidate,
    today: String,
    onAddAnyway: () -> Unit,
    onOpen: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(c.warningTint).border(1.dp, c.borderStrong, shape)
            .padding(start = 12.dp, end = 4.dp, top = 11.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("This expense seems like a duplicate", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(
            "\"${match.title}\" · ${moneySubunits(match.amountSubunits, match.currency)}",
            color = c.ink2,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            InfoChip(EvIcons.Calendar, expenseDateChipLabel(match.expenseDate, today))
            match.payerName?.let { InfoChip(null, "Paid by $it") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            CardAction("Add anyway", c.ink2, onAddAnyway)
            CardAction("Open that one", c.blueText, onOpen)
        }
    }
}

@Composable
private fun InfoChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    label: String,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(99.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(99.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        icon?.let { EvIcon(it, size = 13.dp, tint = c.ink2) }
        Text(label, color = c.ink, fontSize = 12.5.sp, maxLines = 1)
    }
}

@Composable
private fun CardAction(
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Text(
        label,
        color = color,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickableClearingFocus(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    )
}

/**
 * What the attached receipt says, for the duplicate check: the quick read when there is one, else the item
 * scan. Null until a total has been read, since a match needs one.
 */
internal fun receiptFingerprint(
    read: ReceiptSummary?,
    scanned: EditBillState?,
    today: String,
): ReceiptFingerprint? {
    val total = read?.totalSubunits?.takeIf { it > 0 } ?: scanned?.detectedTotalSubunits?.takeIf { it > 0 } ?: return null
    return ReceiptFingerprint(
        merchant = read?.merchantName ?: scanned?.merchantName,
        date = read?.printedDate?.let { trustedReceiptDate(it, today) } ?: scanned?.receiptDate,
        time = read?.printedTime ?: scanned?.printedTime,
        totalSubunits = total,
        currency = read?.currency ?: scanned?.receiptCurrency,
    )
}
