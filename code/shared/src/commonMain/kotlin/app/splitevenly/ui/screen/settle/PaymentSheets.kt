package app.splitevenly.ui.screen.settle

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAmountInput
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvChip
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.amountTextToSubunits
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.screen.expense.ReceiptViewerScreen
import app.splitevenly.ui.screen.expense.ViewerReceipt
import app.splitevenly.ui.screen.expense.format2dp
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.launch

/**
 * A recorded payment as a payments list shows it. [amountSubunits] is what the list is about: this
 * bill's portion on a bill screen, the whole payment on the settle-up screen.
 */
data class PaymentUi(
    val id: String,
    val payerName: String,
    val byMe: Boolean,
    val amountSubunits: Long,
    val maxSubunits: Long = amountSubunits,
    val app: String? = null,
    val dateLabel: String = "",
    val payeeName: String = "",
    val toMe: Boolean = false,
    val totalSubunits: Long = amountSubunits,
    val billCount: Int = 1,
    val dateTimeLabel: String = "",
    val recordedBy: String = "",
    /** Who paid, so a bill can list each person's own payments under their row. */
    val fromUserId: String = "",
    /** The method as stored (`MPESA`), for an editor to pre-select; [app] is its label. */
    val storedMethod: String? = null,
    /** When it was paid, epoch millis. */
    val settledAt: Long = 0L,
    // Payment proof (docs/features/payment-proof.md). [chainId] is what a proof hangs off.
    val chainId: String = id,
    val proofId: String? = null,
    val proofUrl: String? = null,
    val proofMine: Boolean = false,
    /** Who added the screenshot, as a user id. */
    val proofBy: String = "",
    // The local copy while the screenshot is still uploading.
    val proofUploadingModel: String? = null,
    val proofFailed: Boolean = false,
    /** The payment's own currency, for a list that spans groups; blank means the list's currency. */
    val currency: String = "",
    /** One row of a netted payment: it can't be changed on its own from a bill's screen. */
    val linked: Boolean = false,
    /** Replaces [title] when no cash moved in this filter ("Cancelled out with Lisbon"). */
    val titleOverride: String? = null,
    /** "$20.00 cancelled out with Flat bills". */
    val cancelNote: String? = null,
    /** The whole payment, when this row only shows one group's part of it. The sheets always act on this. */
    val whole: PaymentUi? = null,
    /** The part of [totalSubunits] that paid no bill. */
    val extraSubunits: Long = 0L,
) {
    val hasProof: Boolean get() = proofUrl != null || proofUploadingModel != null

    /** Only the two people in a payment may change it (`docs/features/one-time-splits.md` Part B). */
    val canEdit: Boolean get() = byMe || toMe

    val title: String
        get() =
            when {
                titleOverride != null -> titleOverride
                byMe -> "You paid ${payeeName.ifBlank { "them" }}"
                toMe -> "$payerName paid you"
                payeeName.isNotBlank() -> "$payerName paid $payeeName"
                else -> "$payerName paid"
            }
}

/** "$20.00 for bills, $80.00 extra", or null for an ordinary payment. Paying extra back has no bill either. */
internal fun PaymentUi.extraNote(currencyCode: String): String? {
    if (extraSubunits <= 0L) return null
    val bills = totalSubunits - extraSubunits
    if (bills <= 0L) return "Not for a bill"
    return "${moneySubunits(bills, currencyCode)} for bills, ${moneySubunits(extraSubunits, currencyCode)} extra"
}

/** One bill in the read-only "Now covers" preview. */
data class PaymentPreviewLineUi(
    val title: String,
    val dateLabel: String,
    val beforeSubunits: Long,
    val afterSubunits: Long,
)

/** What the edit sheet shows for an entered amount: the per-bill result, or why it can't be saved. */
data class PaymentPreviewUi(
    val lines: List<PaymentPreviewLineUi> = emptyList(),
    val problem: String? = null,
    /** Worth knowing before saving, but not a reason to stop. */
    val warning: String? = null,
)

/**
 * Mockup 8: tap a payment you're part of. Amount first, then when and who recorded it. No balance
 * follow-ups and no permission explanations (brief: "Keep payment screens minimal").
 */
@Composable
fun PaymentActionSheet(
    payment: PaymentUi,
    currencyCode: String,
    onDismiss: () -> Unit,
    onChangeAmount: () -> Unit,
    onRemove: () -> Unit,
    onOpenProof: () -> Unit = {},
    onAddProof: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var closing by remember { mutableStateOf(false) }
    var next by remember { mutableStateOf<(() -> Unit)?>(null) }
    // Removing a payment puts the money back as owed, so it takes a second tap on the same button.
    var confirmRemove by remember { mutableStateOf(false) }
    EvSheetScaffold(
        onDismiss = {
            onDismiss()
            next?.invoke()
        },
        dismissRequested = closing,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(payment.title, color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        moneySubunits(payment.amountSubunits, currencyCode),
                        color = c.ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = EvenlyTheme.monoFamily,
                    )
                    Spacer(Modifier.weight(1f))
                    payment.app?.let { EvChip(it) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (payment.dateTimeLabel.isNotBlank()) Text(payment.dateTimeLabel, color = c.ink2, fontSize = 14.5.sp)
                    if (payment.recordedBy.isNotBlank()) Text("recorded by ${payment.recordedBy}", color = c.ink3, fontSize = 14.5.sp)
                }
                payment.cancelNote?.let { Text(it, color = c.ink2, fontSize = 14.5.sp) }
                payment.extraNote(currencyCode)?.let { Text(it, color = c.ink2, fontSize = 14.5.sp) }
            }
            if (payment.proofFailed) Text("Screenshot did not upload", color = c.danger, fontSize = 14.5.sp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The sheet closes first, so a fresh pick shows on the row instead of behind a stale sheet.
                EvButton(
                    when {
                        payment.proofFailed -> "Retry upload"
                        payment.hasProof -> "View screenshot"
                        else -> "Add screenshot"
                    },
                    {
                        next = if (payment.hasProof && !payment.proofFailed) onOpenProof else onAddProof
                        closing = true
                    },
                    variant = ButtonVariant.Tonal,
                )
                EvButton("Change amount", {
                    next = onChangeAmount
                    closing = true
                }, variant = ButtonVariant.Secondary)
                EvButton(
                    if (confirmRemove) {
                        "Yes, remove ${moneySubunits(payment.amountSubunits, currencyCode)}"
                    } else {
                        "Remove payment"
                    },
                    {
                        if (!confirmRemove) {
                            confirmRemove = true
                        } else {
                            next = onRemove
                            closing = true
                        }
                    },
                    variant = ButtonVariant.Danger,
                )
            }
        }
    }
}

/**
 * Mockup 9: change a payment's amount. [preview] runs for every entered amount and fills the read-only
 * "Now covers" list (shown only when the payment spans more than one bill). Save stays live: an amount
 * that can't be saved shows why on tap, and a refusal from [onSave] keeps the sheet open with the reason.
 */
@Composable
fun PaymentEditSheet(
    payment: PaymentUi,
    currencyCode: String,
    onDismiss: () -> Unit,
    preview: suspend (amountSubunits: Long) -> PaymentPreviewUi,
    onSave: suspend (amountSubunits: Long) -> String?,
) {
    val c = EvenlyTheme.colors
    val scope = rememberCoroutineScope()
    var amountText by remember(payment.id) { mutableStateOf(format2dp(payment.amountSubunits / 100.0)) }
    val entered = amountTextToSubunits(amountText)
    var result by remember { mutableStateOf(PaymentPreviewUi()) }
    var shownProblem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(entered) {
        result = preview(entered)
        shownProblem = null
    }
    val who = if (payment.byMe) "your" else "${payment.payerName}'s"
    EvSheetScaffold(onDismiss, title = "Change $who payment", dismissRequested = closing) {
        // Weighted so a long "Now covers" list scrolls inside the capped sheet and Save stays on screen.
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val meta = listOfNotNull(payment.app, payment.dateTimeLabel.ifBlank { null }).joinToString("  ")
                Text(meta, color = c.ink2, fontSize = 14.5.sp, modifier = Modifier.weight(1f))
                // On a bill screen a settle-up shows only this bill's portion; say so, or "Was $9.00" reads as the whole payment.
                val onThisBill = payment.billCount > 1 && payment.amountSubunits != payment.totalSubunits
                Text(
                    "Was ${moneySubunits(payment.amountSubunits, currencyCode)}${if (onThisBill) " on this bill" else ""}",
                    color = c.ink3,
                    fontSize = 14.5.sp,
                )
            }
            EvAmountInput(
                text = amountText,
                onTextChange = { amountText = it },
                currency = currencyCode,
                amountFontSize = 28.sp,
                helper = shownProblem ?: result.warning,
                helperColor = if (shownProblem != null) c.danger else c.credit,
            )
            if (payment.billCount > 1 && result.lines.isNotEmpty()) {
                Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Cash plus the cancel-out, so without this a $10.00 payment "covers" $60.00.
                    val covers = "Now covers" + payment.cancelNote?.let { " (including $it)" }.orEmpty()
                    Text(covers, color = c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    EvCard(Modifier.weight(1f, fill = false)) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            result.lines.forEachIndexed { i, line ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .then(if (i > 0) Modifier.topHairline(c.border) else Modifier)
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        listOf(line.title, line.dateLabel).filter { it.isNotBlank() }.joinToString(" · "),
                                        color = c.ink,
                                        fontSize = 15.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (line.beforeSubunits != line.afterSubunits) {
                                        Text(
                                            moneySubunits(line.beforeSubunits, currencyCode),
                                            color = c.ink3,
                                            fontSize = 14.5.sp,
                                            fontFamily = EvenlyTheme.monoFamily,
                                            textDecoration = TextDecoration.LineThrough,
                                        )
                                    }
                                    Text(
                                        moneySubunits(line.afterSubunits, currencyCode),
                                        color = c.ink,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = EvenlyTheme.monoFamily,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            EvButton("Save", {
                val problem = result.problem
                if (problem != null) {
                    shownProblem = problem
                } else if (!saving) {
                    saving = true
                    scope.launch {
                        val refused = onSave(entered)
                        saving = false
                        if (refused == null) closing = true else shownProblem = refused
                    }
                }
            })
        }
    }
}

@Preview
@Composable
private fun PaymentEditSheetPreview() {
    EvenlyTheme {
        PaymentEditSheet(
            payment =
                PaymentUi(
                    id = "p1",
                    payerName = "Alice",
                    byMe = false,
                    toMe = true,
                    payeeName = "Bob",
                    amountSubunits = 1500,
                    billCount = 2,
                    app = "Venmo",
                    dateTimeLabel = "Nov 19, 9:58 PM",
                ),
            currencyCode = "USD",
            onDismiss = {},
            preview = {
                PaymentPreviewUi(
                    listOf(
                        PaymentPreviewLineUi("Groceries", "Nov 12", 900, 500),
                        PaymentPreviewLineUi("Internet", "Nov 15", 600, 0),
                    ),
                )
            },
            onSave = { null },
        )
    }
}

/** How many payments a list shows before "Show all" where payments aren't the point of the screen. */
const val PAYMENTS_COLLAPSED = 2

/**
 * A list of payments, newest first, under [title]. Rows you're a party to carry a chevron and open [onOpen],
 * where the change and screenshot actions are spelled out; the rest do nothing. A list longer than
 * [collapsedCount] starts folded behind "Show all N"; null never folds.
 */
@Composable
fun PaymentListSection(
    payments: List<PaymentUi>,
    currencyCode: String,
    onOpen: (PaymentUi) -> Unit,
    onOpenProof: (PaymentUi) -> Unit = {},
    title: String = "Payments",
    collapsedCount: Int? = null,
) {
    if (payments.isEmpty()) return
    val c = EvenlyTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }
    val folds = collapsedCount != null && payments.size > collapsedCount
    val shown = if (folds && !expanded) payments.take(collapsedCount ?: 0) else payments
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
        EvCard {
            shown.forEachIndexed { i, p ->
                PaymentRow(p, currencyCode, divided = i > 0, onOpen = { onOpen(p.whole ?: p) }, onOpenProof = { onOpenProof(p.whole ?: p) })
            }
            if (folds) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .topHairline(c.border)
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Text(
                        if (expanded) "Show less" else "Show all ${payments.size}",
                        color = c.blueText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    EvIcon(EvIcons.ChevD, size = 16.dp, tint = c.blueText, modifier = Modifier.rotate(if (expanded) 180f else 0f))
                }
            }
        }
    }
}

@Composable
private fun PaymentRow(
    p: PaymentUi,
    currencyCode: String,
    divided: Boolean,
    onOpen: () -> Unit,
    onOpenProof: () -> Unit,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (divided) Modifier.topHairline(c.border) else Modifier)
            .then(if (p.canEdit) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(p.title, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            val sub =
                listOfNotNull(
                    p.app,
                    p.dateLabel.ifBlank { null },
                    if (p.billCount > 1) "${p.billCount} bills" else null,
                    p.extraNote(p.currency.ifBlank { currencyCode }),
                ).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, color = c.ink2, fontSize = 13.5.sp)
            p.cancelNote?.let { Text(it, color = c.ink2, fontSize = 13.5.sp) }
            if (p.proofFailed) Text("Screenshot did not upload", color = c.danger, fontSize = 13.5.sp)
        }
        if (p.hasProof) {
            PaymentProofThumb(p.proofUrl, p.proofUploadingModel, onOpen = onOpenProof, onAdd = null, width = 28.dp, height = 36.dp)
        }
        Text(
            moneySubunits(p.amountSubunits, p.currency.ifBlank { currencyCode }),
            color = c.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = EvenlyTheme.monoFamily,
        )
        if (p.canEdit) EvIcon(EvIcons.ChevR, size = 16.dp, tint = c.ink3)
    }
}

/**
 * A payment's screenshot full screen, captioned with the payment it belongs to. Only whoever added it may
 * delete it ([onRemove] null otherwise); either person in the payment may replace it ([onReplace]).
 */
@Composable
fun PaymentProofViewer(
    payment: PaymentUi,
    currencyCode: String,
    onClose: () -> Unit,
    onRemove: (() -> Unit)?,
    onReplace: (() -> Unit)? = null,
    onReport: (() -> Unit)? = null,
) {
    // While a replacement uploads, the local copy is the current screenshot.
    val url = payment.proofUploadingModel ?: payment.proofUrl ?: return
    ReceiptViewerScreen(
        receipts = listOf(ViewerReceipt(payment.proofId ?: payment.id, url, isPdf = false, reportable = payment.proofId != null && !payment.proofMine)),
        onClose = onClose,
        onDeleteReceipt = onRemove?.let { remove -> { _ -> remove() } },
        title = "Payment screenshot",
        caption = listOfNotNull("${payment.title} ${moneySubunits(payment.totalSubunits, currencyCode)}", payment.app).joinToString(" · "),
        captionDetail =
            listOfNotNull(payment.dateLabel.ifBlank { null }, payment.recordedBy.ifBlank { null }?.let { "recorded by $it" })
                .joinToString(" · ")
                .ifBlank { null },
        noun = "screenshot",
        onReplace = onReplace,
        onReport = onReport?.let { report -> { _ -> report() } },
    )
}
