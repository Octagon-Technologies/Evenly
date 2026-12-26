package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** A person as the sheet names them. [name] is already capitalized; it is not used when [isMe]. */
data class SheetPersonUi(
    val userId: String,
    val name: String,
    val isMe: Boolean,
)

data class PaymentInTheWayUi(
    val from: SheetPersonUi,
    val to: SheetPersonUi,
    val amountSubunits: Long,
    val currency: String,
    val dateLabel: String,
    val method: String?,
    val alsoFor: List<String>,
)

/** The payments between the editor and the change they asked for. [ids] is what they agree to remove. */
data class PaymentsInTheWayUi(
    val ids: Set<String>,
    val payments: List<PaymentInTheWayUi>,
    /** Who the bill is changing to, or null when only its currency changes. */
    val newPayer: SheetPersonUi?,
    val newCurrency: String? = null,
) {
    val title: String
        get() =
            when {
                newPayer == null -> "Change the currency to $newCurrency?"
                newPayer.isMe -> "Change who paid to you?"
                else -> "Change who paid to ${newPayer.name}?"
            }

    /** What was paid, and what each of those people owes once it is gone. */
    val body: String
        get() {
            val payers = payments.map { it.from }.distinctBy { it.userId }
            val payees = payments.map { it.to }.distinctBy { it.userId }
            val one = payers.singleOrNull()
            val who = if (one != null) one.label() else "${payers.size} people"
            val paid = payees.singleOrNull()?.let { "$who already paid ${it.label(start = false)} for this." } ?: "$who already made payments for this."
            val which =
                when {
                    payments.size == 1 -> "that payment"
                    one != null -> "those payments"
                    else -> "their payments"
                }
            // The new payer and the old one won't owe on this bill, so the sentence can't promise that they will.
            val nobodyOwes = newPayer != null && payers.any { p -> p.userId == newPayer.userId }
            if (nobodyOwes) return "$paid Remove $which to change who paid."
            val owes =
                when {
                    one == null -> "they'll owe"
                    one.isMe -> "you'll owe"
                    else -> "${one.name} will owe"
                }
            return "$paid Remove $which, and $owes ${newPayer?.let { "${it.label(start = false)} instead" } ?: "in $newCurrency instead"}."
        }

    val confirmLabel: String get() = if (payments.size == 1) "Remove payment and save" else "Remove ${payments.size} payments and save"
}

private fun SheetPersonUi.label(start: Boolean = true) = if (isMe) (if (start) "You" else "you") else name

internal fun alsoPaidFor(titles: List<String>): String? {
    val names =
        when (titles.size) {
            0 -> return null
            1 -> titles[0]
            2 -> "${titles[0]} and ${titles[1]}"
            else -> "${titles[0]}, ${titles[1]} and ${titles.size - 2} more"
        }
    return "Also paid for $names. ${if (titles.size == 1) "That" else "Those"} will be unpaid again."
}

/** Shown when a bill's payer or currency changes after people paid: which payments go, and what goes with them. */
@Composable
fun PaymentsInTheWaySheet(
    state: PaymentsInTheWayUi,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    var confirmed by remember(state) { mutableStateOf(false) }
    var closing by remember(state) { mutableStateOf(false) }
    // The change is applied once the sheet is gone, so a second tap can't send it twice.
    EvSheetScaffold(
        onDismiss = { if (confirmed) onConfirm() else onDismiss() },
        title = state.title,
        dimBackground = true,
        dismissRequested = closing,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(state.body, color = c.ink2, fontSize = 15.sp)
            EvCard {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    state.payments.forEachIndexed { i, p -> PaymentRow(p, Modifier.then(if (i > 0) Modifier.topHairline(c.border) else Modifier)) }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EvButton(
                    state.confirmLabel,
                    {
                        confirmed = true
                        closing = true
                    },
                    Modifier.fillMaxWidth(),
                    variant = ButtonVariant.Danger,
                )
                EvButton("Cancel", { closing = true }, Modifier.fillMaxWidth(), variant = ButtonVariant.Dismiss)
            }
        }
    }
}

@Composable
private fun PaymentRow(
    payment: PaymentInTheWayUi,
    modifier: Modifier,
) {
    val c = EvenlyTheme.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EvAvatar(payment.from.name, me = payment.from.isMe, size = AvatarSize.Md)
        Column(Modifier.weight(1f)) {
            Text(
                "${payment.from.label()} paid ${payment.to.label(start = false)}",
                color = c.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(listOfNotNull(payment.dateLabel, payment.method).joinToString(" · "), color = c.ink3, fontSize = 14.sp)
            alsoPaidFor(payment.alsoFor)?.let { Text(it, color = c.ink2, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp)) }
        }
        Text(
            moneySubunits(payment.amountSubunits, payment.currency),
            color = c.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = EvenlyTheme.monoFamily,
        )
    }
}
