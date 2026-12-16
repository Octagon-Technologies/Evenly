package app.splitevenly.ui.screen.group

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.ChipVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvChip
import app.splitevenly.ui.components.EvEmptyState
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.components.EvSectionLabel
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.people.subtractedNextTime
import app.splitevenly.ui.screen.settle.PaymentEditOverlays
import app.splitevenly.ui.screen.settle.PaymentListSection
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.screen.settle.rememberPaymentEditState
import app.splitevenly.ui.theme.EvenlyTheme

data class CategorySpendUi(val icon: ImageVector, val label: String, val amount: Double, val fraction: Float, val color: Color)

/** One payment inside the double-payment review, already formatted. [settlementId] drives the void. */
data class PaymentReviewUi(
    val settlementId: String,
    /** "Dec 14, added by you". */
    val label: String,
    val sub: String,
    val amountText: String,
)

/**
 * Extra money between the viewer and [peerName] in this group (`docs/features/overpayments.md`). The balance
 * below already counts it; a card says where it came from. [youPaid] is who gave it.
 */
sealed interface OverpaymentUi {
    val peerUserId: String
    val peerName: String
    val youPaid: Boolean
    val extraText: String

    /** The last two payments are for the same amount. [payments] are those two, newest first. */
    data class Twice(
        override val peerUserId: String,
        override val peerName: String,
        override val youPaid: Boolean,
        override val extraText: String,
        val payments: List<PaymentReviewUi>,
    ) : OverpaymentUi {
        /** Named after its two payments, so saying "both are real" does not silence the next pair. */
        val key: String get() = payments.map { it.settlementId }.sorted().joinToString("_")
    }

    data class PaidExtra(
        override val peerUserId: String,
        override val peerName: String,
        override val youPaid: Boolean,
        override val extraText: String,
    ) : OverpaymentUi

    /** A bill's share went down after it was paid. */
    data class ShareWentDown(
        override val peerUserId: String,
        override val peerName: String,
        override val youPaid: Boolean,
        override val extraText: String,
        val expenseId: String,
        val title: String,
        val paidText: String,
        val owesText: String,
    ) : OverpaymentUi
}

/** Everything a card can do. */
internal class OverpaymentActions(
    val onVoid: (settlementId: String) -> Unit,
    val onBothReal: (OverpaymentUi.Twice) -> Unit,
    val onSeePayments: () -> Unit,
    val onSeeBill: (expenseId: String) -> Unit,
)

@Composable
internal fun OverpaymentCard(
    o: OverpaymentUi,
    actions: OverpaymentActions,
) {
    when (o) {
        is OverpaymentUi.Twice -> {
            DoublePaymentCard(o, actions)
        }

        is OverpaymentUi.PaidExtra -> {
            ExtraCard(
                title = if (o.youPaid) "You paid ${o.peerName} ${o.extraText} extra" else "${o.peerName} paid you ${o.extraText} extra",
                body = subtractedNextTime(o.peerName, o.youPaid),
                action = "See payments",
                onAction = actions.onSeePayments,
            )
        }

        is OverpaymentUi.ShareWentDown -> {
            ExtraCard(
                title = if (o.youPaid) "Your share of ${o.title} went down" else "${o.peerName}'s share of ${o.title} went down",
                body =
                    if (o.youPaid) {
                        "You paid ${o.paidText} and now owe ${o.owesText}. ${o.peerName} owes you the extra ${o.extraText}."
                    } else {
                        "${o.peerName} paid ${o.paidText} and now owes ${o.owesText}. You owe ${o.peerName} the extra ${o.extraText}."
                    },
                action = "See bill",
                onAction = { actions.onSeeBill(o.expenseId) },
            )
        }
    }
}

@Composable
private fun CardShell(content: @Composable ColumnScope.() -> Unit) {
    val c = EvenlyTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.page)
            .border(1.dp, c.credit.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
        content = content,
    )
}

@Composable
private fun CardText(
    icon: ImageVector,
    title: String,
    body: String,
) {
    val c = EvenlyTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(c.credit.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) { EvIcon(icon, size = 19.dp, tint = c.credit) }
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(body, color = c.ink2, fontSize = 13.sp)
        }
    }
}

@Composable
private fun ExtraCard(
    title: String,
    body: String,
    action: String,
    onAction: () -> Unit,
) = CardShell {
    CardText(EvIcons.Wallet, title, body)
    EvButton(action, onAction, variant = ButtonVariant.Secondary, small = true, fillMaxWidth = false)
}

/** Asks about the two matching payments, and opens them so the one recorded by mistake can be removed. */
@Composable
private fun DoublePaymentCard(
    o: OverpaymentUi.Twice,
    actions: OverpaymentActions,
) {
    val c = EvenlyTheme.colors
    var open by remember(o.key) { mutableStateOf(false) }
    // Removing a payment is a money action, so it is confirmed first. Holds the payment pending confirm.
    var confirmRemove by remember(o.key) { mutableStateOf<PaymentReviewUi?>(null) }
    val amount = o.payments.first().amountText
    CardShell {
        CardText(
            EvIcons.Alert,
            "Possible double payment",
            if (o.youPaid) {
                "A $amount payment to ${o.peerName} is here twice, and that is ${o.extraText} more than you owed."
            } else {
                "A $amount payment from ${o.peerName} is here twice, and that is ${o.extraText} more than ${o.peerName} owed."
            },
        )
        AnimatedVisibility(visible = open) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                o.payments.forEach { p ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.surface)
                            .border(1.dp, c.border, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.label, color = c.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                            if (p.sub.isNotBlank()) Text(p.sub, color = c.ink3, fontSize = 11.5.sp)
                        }
                        Text(p.amountText, color = c.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = EvenlyTheme.monoFamily)
                        EvButton("Remove", onClick = { confirmRemove = p }, variant = ButtonVariant.Danger, small = true, fillMaxWidth = false)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EvButton(
                if (open) "Hide payments" else "Review payments",
                onClick = { open = !open },
                variant = ButtonVariant.Secondary,
                small = true,
                modifier = Modifier.weight(1f),
            )
            EvButton(
                "Both are real",
                onClick = { actions.onBothReal(o) },
                variant = ButtonVariant.Secondary,
                small = true,
                modifier = Modifier.weight(1f),
            )
        }
    }

    confirmRemove?.let { p ->
        EvModalScaffold(onDismiss = { confirmRemove = null }) {
            Text("Remove this payment?", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                "The ${p.amountText} comes off what ${if (o.youPaid) "you" else o.peerName} paid. You can always record it again if you remove it by mistake.",
                color = c.ink2, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EvButton("Cancel", { confirmRemove = null }, variant = ButtonVariant.Secondary, modifier = Modifier.weight(1f))
                EvButton("Remove", { confirmRemove = null; actions.onVoid(p.settlementId) }, variant = ButtonVariant.Danger, modifier = Modifier.weight(1f))
            }
        }
    }
}
