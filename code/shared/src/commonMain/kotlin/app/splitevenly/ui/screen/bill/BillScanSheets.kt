package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.platform.PickSource
import app.splitevenly.ui.screen.expense.ReceiptSourceIcon
import app.splitevenly.ui.theme.EvenlyTheme

@Composable
internal fun ScanSourceRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (icon) {
            EvIcons.Camera -> ReceiptSourceIcon(PickSource.Camera)
            EvIcons.Image -> ReceiptSourceIcon(PickSource.Photos)
            EvIcons.Archive -> ReceiptSourceIcon(PickSource.Files)
            else -> EvIcon(icon, size = 20.dp, tint = c.blueText)
        }
        Text(label, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

/** A half-entered item or extra is still a person's draft, even before it can be saved. */
internal fun EditBillState.hasReceiptDraftEntries(): Boolean =
    items.any { !it.isUntouched() } ||
        listOf(taxText, gratuityText, otherChargesText, tipText, discountText).any { it.isNotBlank() }

/** The existing Add merge deliberately treats an empty bill as Replace. Preserve incomplete
 *  rows and typed extras too when Add is explicitly chosen for a receipt handoff. */
internal fun mergeReceiptScan(current: EditBillState, scanned: EditBillState, mode: ScanMergeMode): ScanMergeResult {
    if (mode != ScanMergeMode.ADD || current.items.any { it.isComplete() } || !current.hasReceiptDraftEntries()) {
        return mergeScan(current, scanned, mode)
    }
    return ScanMergeResult(
        state = current.copy(
            items = current.items.filterNot { it.isUntouched() } + scanned.items,
            taxText = current.taxText.ifBlank { scanned.taxText },
            gratuityText = current.gratuityText.ifBlank { scanned.gratuityText },
            otherChargesText = current.otherChargesText.ifBlank { scanned.otherChargesText },
            tipText = current.tipText.ifBlank { scanned.tipText },
            discountText = current.discountText.ifBlank { scanned.discountText },
            verified = current.verified && scanned.verified,
        ),
        suggestions = emptyList(),
    )
}
