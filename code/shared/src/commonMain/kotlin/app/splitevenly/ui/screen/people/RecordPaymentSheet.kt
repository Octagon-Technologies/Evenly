package app.splitevenly.ui.screen.people

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.SplitCheck
import app.splitevenly.domain.people.SplitTarget
import app.splitevenly.domain.people.checkSplit
import app.splitevenly.domain.people.oldestFirst
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.ui.components.EvAmountInput
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvParticipantChip
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.amountTextToSubunits
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.settle.PaymentProofTile
import app.splitevenly.ui.screen.settle.PeerPaymentHandle
import app.splitevenly.ui.theme.EvenlyTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** "40.00" for an editable field; no symbol, no thousands separator. */
private fun plain(subunits: Long): String = "${subunits / 100}.${(subunits % 100).toString().padStart(2, '0')}"

/** A group the cash can go to, with what it still needs after the two sides cancelled. */
data class CashTargetUi(
    val target: SplitTarget,
    val groupName: String,
    val groupEmoji: String,
)

/**
 * "You paid Cynthia", or "Cynthia paid you" when not [viewerPays]: the cash for a netted amount, filled in
 * with all of it. Any lower amount is a part payment.
 *
 * With several [targets] the cash is spread over them oldest first. "Change" makes every group editable, and
 * editing one never moves the others. Save stays live; when the amount or the split is off it shakes the bar,
 * outlines any group set above its balance, and writes nothing.
 *
 * A [handles] chip opens that app for the typed amount ([onOpenApp]) and leaves the sheet up, so coming back
 * lands on Save. [onSave] gets the app that was opened, if any.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecordPaymentSheet(
    personName: String,
    currency: String,
    viewerPays: Boolean,
    targets: List<CashTargetUi>,
    /** False when some open expenses were left unticked, so the amount is not everything owed. */
    everything: Boolean,
    onDismiss: () -> Unit,
    onSave: (split: Map<String, Long>, app: PaymentApp?) -> Unit,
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
    val splitTargets = targets.map { it.target }
    val owed = splitTargets.sumOf { it.balanceSubunits }
    var amountText by remember { mutableStateOf(plain(owed)) }
    val paid = amountTextToSubunits(amountText)
    var editing by remember { mutableStateOf(false) }
    val edits = remember { mutableStateMapOf<String, String>() }
    val split: Map<String, Long> =
        if (editing) {
            targets.associate { it.target.groupId to amountTextToSubunits(edits[it.target.groupId] ?: "") }
        } else {
            oldestFirst(paid, splitTargets)
        }
    val check = checkSplit(paid, split, splitTargets)
    val status = cashStatus(paid, owed, check, editing, currency)
    var showProblems by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<PeerPaymentHandle?>(null) }
    val shake = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    fun refuse() {
        showProblems = true
        scope.launch {
            for (x in listOf(-10f, 10f, -6f, 6f, 0f)) shake.animateTo(x, tween(55))
        }
    }

    EvSheetScaffold(
        onDismiss = onDismiss,
        title = if (viewerPays) "You paid $personName" else "$personName paid you",
        dimBackground = true,
    ) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EvAmountInput(
                text = amountText,
                onTextChange = { amountText = it },
                currency = currency,
                helper = "${owesLabel(personName, viewerPays)} ${moneySubunits(owed, currency)} ${if (everything) "in all" else "for what you ticked"}.",
            )
            // One group has nothing to split: the amount is the payment. The box only earns its place at two.
            if (targets.size > 1) {
                Column(
                    Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(12.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row {
                        Text(
                            if (editing) "Your split" else "Oldest first",
                            style = t.caption.copy(color = c.ink3),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            if (editing) "Oldest first" else "Change",
                            style = t.caption.copy(color = c.blueText, fontWeight = FontWeight.SemiBold),
                            modifier =
                                Modifier.clickable {
                                    if (!editing) {
                                        split.forEach { (g, v) -> edits[g] = plain(v) }
                                    } else {
                                        edits.clear()
                                    }
                                    editing = !editing
                                    showProblems = false
                                },
                        )
                    }
                    targets.forEach { group ->
                        val target = group.target
                        val value = split[target.groupId] ?: 0L
                        val bad = showProblems && target.groupId in check.overBalance
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${group.groupEmoji} ${group.groupName}", style = t.body)
                                val left = target.balanceSubunits - value
                                Text(
                                    if (left <=
                                        0
                                    ) {
                                        "Clears it"
                                    } else {
                                        "${moneySubunits(left, currency)} left of ${moneySubunits(target.balanceSubunits, currency)}"
                                    },
                                    style = t.caption.copy(color = c.ink3),
                                )
                            }
                            val shape = RoundedCornerShape(8.dp)
                            val boxMod =
                                Modifier
                                    .widthIn(min = 84.dp)
                                    .background(c.page, shape)
                                    .border(1.5.dp, if (bad) c.danger else c.border, shape)
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            if (editing) {
                                BasicTextField(
                                    value = edits[target.groupId] ?: "",
                                    onValueChange = { edits[target.groupId] = it.filter { ch -> ch.isDigit() || ch == '.' } },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    textStyle = t.rowValue.copy(color = if (bad) c.danger else c.ink, textAlign = TextAlign.End),
                                    cursorBrush = SolidColor(c.blue),
                                    modifier = boxMod.width(84.dp),
                                )
                            } else {
                                Text(moneySubunits(value, currency), style = t.rowValue.copy(textAlign = TextAlign.End), modifier = boxMod)
                            }
                        }
                    }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(shake.value.roundToInt(), 0) }
                    .background(if (status.ok) c.settledTint else c.creditTint, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                val style = t.caption.copy(color = if (status.ok) c.settled else c.credit, fontWeight = FontWeight.SemiBold)
                Text(status.progress, style = style, modifier = Modifier.weight(1f))
                Text(status.remark, style = style)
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
                                    if (status.ok) {
                                        opened = h
                                        onOpenApp(h, paid)
                                    } else {
                                        refuse()
                                    }
                                },
                            )
                        }
                    }
                    opened?.let { h ->
                        Text(
                            (if (h.app == PaymentApp.ZELLE) "Copied ${h.handle}." else "Opened ${h.label} for ${h.handle}.") +
                                " Save once it went through.",
                            style = t.caption.copy(color = c.ink2),
                        )
                    }
                }
            }
            PaymentProofTile(personName, proofModel, onPick = onPickProof, onRemove = onRemoveProof)
        }
        Column(
            Modifier.padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            saveProblem?.let { Text(it, style = t.caption.copy(color = c.danger)) }
            EvButton(
                "Save payment",
                { if (status.ok) onSave(split.filterValues { it > 0 }, opened?.app) else refuse() },
                loading = saving,
            )
        }
    }
}

/** The bar under the amount: how much of the balance this pays, and what that leaves. */
internal data class CashStatus(
    val progress: String,
    val remark: String,
    /** It can be saved. A part payment is fine; only nothing, too much, or a split that is off is not. */
    val ok: Boolean,
)

internal fun cashStatus(
    paid: Long,
    owed: Long,
    check: SplitCheck,
    editing: Boolean,
    currency: String,
): CashStatus {
    fun money(subunits: Long) = moneySubunits(subunits, currency)
    val ofOwed = "${money(paid)} of ${money(owed)}"
    val left = owed - paid
    return when {
        paid <= 0 -> CashStatus(ofOwed, "Enter an amount", ok = false)
        left < 0 -> CashStatus(ofOwed, "${money(-left)} over", ok = false)
        editing && check.overBalance.isNotEmpty() -> CashStatus(ofOwed, "A group is over", ok = false)
        editing && check.leftSubunits > 0 -> CashStatus(ofOwed, "${money(check.leftSubunits)} not placed", ok = false)
        editing && check.leftSubunits < 0 -> CashStatus(ofOwed, "${money(-check.leftSubunits)} too much placed", ok = false)
        left > 0 -> CashStatus(ofOwed, "${money(left)} left", ok = true)
        else -> CashStatus(ofOwed, "Adds up", ok = true)
    }
}
