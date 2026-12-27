package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.settlement.CashPlan
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.ui.components.EvAmountInput
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvParticipantChip
import app.splitevenly.ui.components.EvPayAmountPicker
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.LocalSheetDockedAboveNav
import app.splitevenly.ui.components.amountTextToSubunits
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.plainAmount
import app.splitevenly.ui.screen.settle.PaymentProofTile
import app.splitevenly.ui.screen.settle.PeerPaymentHandle
import app.splitevenly.ui.screen.settle.ProofConsentHost
import app.splitevenly.ui.screen.settle.rememberProofConsent
import app.splitevenly.ui.theme.EvenlyTheme

/** The newest payment the same way round, which is what a second entry of it would repeat. */
data class LastPaymentUi(
    val amountSubunits: Long,
    /** "Dec 14". */
    val dateLabel: String,
)

/**
 * "You paid Cynthia", or "Cynthia paid you" when not [viewerPays]: one amount, filled in with what [ticked]
 * comes to, and one button. A smaller amount is a part payment and clears the oldest first.
 *
 * Paying more than is owed is allowed. The sheet says what happens to the rest as it is typed and the button
 * becomes "Record anyway"; nothing is blocked and no second question is asked
 * (`docs/features/overpayments.md`). Only an empty amount doesn't save.
 *
 * A [handles] chip opens that app for the typed amount ([onOpenApp]) and leaves the sheet up, so coming back
 * lands on the button. [onSave] gets the app that was opened, if any.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecordPaymentSheet(
    personName: String,
    currency: String,
    viewerPays: Boolean,
    /** What was ticked. Empty when paying ahead with nothing owed. */
    ticked: NetPayment,
    /** Everything open between the two, ticked or not. */
    all: NetPayment,
    onDismiss: () -> Unit,
    onSave: (CashPlan, app: PaymentApp?) -> Unit,
    lastPayment: LastPaymentUi? = null,
    /** False when the sheet opened straight from a Pay back button: no ticks were on screen to refer to. */
    showsTicks: Boolean = true,
    saving: Boolean = false,
    saveProblem: String? = null,
    handles: List<PeerPaymentHandle> = emptyList(),
    onOpenApp: (PeerPaymentHandle, amountSubunits: Long) -> Unit = { _, _ -> },
    proofModel: String? = null,
    onPickProof: () -> Unit = {},
    onRemoveProof: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var amountText by remember { mutableStateOf(if (ticked.netSubunits > 0) plainAmount(ticked.netSubunits) else "") }
    val plan = CashPlan(ticked, all, viewerPays, amountTextToSubunits(amountText))
    val note = cashNote(plan, ticked, all, viewerPays, personName, currency, lastPayment, showsTicks)
    var askedForAmount by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<PeerPaymentHandle?>(null) }
    val consent = rememberProofConsent()

    fun ifEntered(act: () -> Unit) {
        if (plan.paidSubunits > 0) act() else askedForAmount = true
    }

    EvSheetScaffold(
        onDismiss = onDismiss,
        title = if (viewerPays) "You paid $personName" else "$personName paid you",
        // Inside a group tab the dim would stop short of the status bar and the bottom nav.
        dimBackground = !LocalSheetDockedAboveNav.current,
    ) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val warn = note.title != null
            val helper = if (warn) null else note.body
            val helperColor = if (askedForAmount && plan.paidSubunits <= 0) c.danger else c.ink3
            if (ticked.netSubunits > 0) {
                EvPayAmountPicker(
                    text = amountText,
                    onTextChange = { amountText = it },
                    fullSubunits = ticked.netSubunits,
                    currency = currency,
                    helper = helper,
                    helperColor = helperColor,
                )
            } else {
                EvAmountInput(
                    text = amountText,
                    onTextChange = { amountText = it },
                    currency = currency,
                    helper = helper,
                    helperColor = helperColor,
                )
            }
            note.title?.let { title ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            c.creditTint,
                            RoundedCornerShape(12.dp),
                        ).padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(title, style = t.body.copy(color = c.credit, fontWeight = FontWeight.SemiBold))
                    Text(note.body, style = t.caption.copy(color = c.ink))
                }
            }
            if (handles.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Pay with", style = t.caption.copy(color = c.ink2, fontWeight = FontWeight.SemiBold))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        handles.forEach { h ->
                            EvParticipantChip(
                                h.label,
                                selected = h == opened,
                                leading = { EvIcon(EvIcons.Wallet, size = 15.dp) },
                                onClick = {
                                    ifEntered {
                                        opened = h
                                        onOpenApp(h, plan.paidSubunits)
                                    }
                                },
                            )
                        }
                    }
                    opened?.let { h ->
                        Text(
                            (if (h.app == PaymentApp.ZELLE) "Copied ${h.handle}." else "Opened ${h.label} for ${h.handle}.") +
                                " Record it here once it went through.",
                            style = t.caption.copy(color = c.ink2),
                        )
                    }
                }
            }
            PaymentProofTile(personName, proofModel, onPick = { consent.ask(onPickProof) }, onRemove = onRemoveProof)
        }
        Column(
            Modifier.padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            saveProblem?.let { Text(it, style = t.caption.copy(color = c.danger)) }
            EvButton(
                if (note.title != null) "Record anyway" else "Record payment",
                { ifEntered { onSave(plan, opened?.app) } },
                loading = saving,
            )
        }
    }
    ProofConsentHost(consent)
}

/** What the sheet says about the typed amount. A [title] makes it a warning. */
internal data class CashNote(
    val body: String,
    val title: String? = null,
)

internal fun cashNote(
    plan: CashPlan,
    ticked: NetPayment,
    all: NetPayment,
    viewerPays: Boolean,
    name: String,
    currency: String,
    lastPayment: LastPaymentUi?,
    showsTicks: Boolean = true,
): CashNote {
    fun money(subunits: Long) = moneySubunits(subunits, currency)
    val paid = plan.paidSubunits
    val someTicked = ticked.lines.size < all.lines.size
    val left = ticked.netSubunits - paid
    if (paid <= 0) return CashNote("Enter how much was paid.")
    if (plan.extraSubunits > 0) {
        val owesBack = if (viewerPays) "$name will owe you" else "You will owe $name"
        val twice = lastPayment?.takeIf { it.amountSubunits == paid }
        if (twice != null) {
            return CashNote(
                "${money(paid)} ${if (viewerPays) "to" else "from"} $name is already recorded on ${twice.dateLabel}. " +
                    "If this is a new payment, ${owesBack.replaceFirstChar { if (viewerPays) it else 'y' }} ${money(
                        plan.owedBackSubunits,
                    )}.",
                title = "Possible double payment",
            )
        }
        return CashNote(
            "$owesBack ${money(plan.owedBackSubunits)}. ${subtractedNextTime(name, viewerPays)}",
            title = "${money(plan.extraSubunits)} more than ${if (viewerPays) "you owe" else "$name owes"}",
        )
    }
    if (!showsTicks) {
        val stillOwed = (if (all.viewerPays == viewerPays) all.netSubunits else ticked.netSubunits) - paid
        return CashNote(if (stillOwed > 0) "${money(stillOwed)} left after this." else "Clears what you owe.")
    }
    return when {
        plan.beyondTicked -> CashNote("${money(-left)} more than you ticked, so it pays everything, oldest first.")
        left > 0 -> CashNote("${money(left)} left after this.")
        someTicked -> CashNote("Clears what you ticked.")
        viewerPays -> CashNote("Clears what you owe.")
        else -> CashNote("Clears what $name owes you.")
    }
}

/** What happens to extra money, from whichever side paid it. */
internal fun subtractedNextTime(
    name: String,
    viewerPaid: Boolean,
): String =
    if (viewerPaid) {
        "This will be subtracted the next time you owe $name money."
    } else {
        "This will be subtracted the next time $name owes you money."
    }
