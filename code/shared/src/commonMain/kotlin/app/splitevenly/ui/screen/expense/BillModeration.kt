package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvContextMenu
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvMenuAction
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.moderation.firstNameOf
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.theme.EvenlyTheme

/** Who added a bill and its photos, and what can be done about them (docs/features/report-and-block.md). */
data class BillModerationUi(
    /** Null when the viewer added the bill: nobody reports or blocks themselves. */
    val addedBy: String? = null,
    val knowsAddedBy: Boolean = true,
    val blocked: Boolean = false,
    /** "1 photo from Bob". */
    val photoNote: String? = null,
    /** Photos left out because their uploader is blocked. */
    val hiddenPhotos: Int = 0,
    val onReportBill: () -> Unit = {},
    val onBlock: () -> Unit = {},
    val onUnblock: () -> Unit = {},
    val onReportPhoto: (receiptId: String) -> Unit = {},
    val onReportProof: (PaymentUi) -> Unit = {},
    /** Non-null while the bill's name is hidden. */
    val onShowName: (() -> Unit)? = null,
)

/** The bill's ⋯ menu (screen 1). */
@Composable
internal fun BillMoreMenu(m: BillModerationUi) {
    if (m.addedBy == null) return
    var open by remember { mutableStateOf(false) }
    val who = if (m.knowsAddedBy) firstNameOf(m.addedBy) else "this person"
    Box {
        EvIconButton(EvIcons.More, { open = true }, label = "More options")
        EvContextMenu(
            expanded = open,
            onDismiss = { open = false },
            cornerRadius = 12.dp,
            actions =
                listOf(
                    EvMenuAction("Report this bill", EvIcons.Flag, onClick = m.onReportBill),
                    if (m.blocked) {
                        EvMenuAction("Unblock $who", EvIcons.Ban, onClick = m.onUnblock)
                    } else {
                        EvMenuAction("Block $who", EvIcons.Ban, destructive = true, onClick = m.onBlock)
                    },
                ),
        )
    }
}

/** "Bob added and paid this", or "Maya paid" with who added it when that was someone else. */
@Composable
internal fun PaidByText(
    payerName: String,
    iPaid: Boolean,
    addedBy: String?,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    val payerAdded = !iPaid && addedBy == payerName
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(if (iPaid) "You" else payerName) }
            append(
                when {
                    payerAdded -> " added and paid this"
                    iPaid -> " paid this"
                    else -> " paid"
                },
            )
            if (addedBy != null && !payerAdded) {
                withStyle(SpanStyle(color = c.ink2, fontSize = 14.5.sp)) { append("\nAdded by $addedBy") }
            }
        },
        modifier = modifier,
        color = c.ink,
        fontSize = 15.sp,
    )
}

internal fun photoCount(n: Int): String = if (n == 1) "1 photo" else "$n photos"
