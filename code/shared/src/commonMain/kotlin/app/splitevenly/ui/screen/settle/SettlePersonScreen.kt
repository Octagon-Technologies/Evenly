package app.splitevenly.ui.screen.settle

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAmountInput
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvCheck
import app.splitevenly.ui.components.EvDivider
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvKeyboardDoneBar
import app.splitevenly.ui.components.EvParticipantChip
import app.splitevenly.ui.components.EvSegmented
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.amountTextToSubunits
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.imeAndDoneBarPadding
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.screen.expense.format2dp
import app.splitevenly.ui.theme.EvenlyTheme

/** One expense the current user owes the payee, checkable on the settle screen. */
data class SettleShareUi(
    val expenseId: String,
    val title: String,
    val date: String,
    val amountSubunits: Long,
)

/** One of the payee's payment handles, shown as a "Pay with" choice. */
data class PeerPaymentHandle(
    val app: PaymentApp,
    val label: String,
    val handle: String,
)

internal data class ExternalPaymentAttempt(
    val handle: PeerPaymentHandle,
    val currency: String,
    val amount: Long,
    val ceiling: Long,
    val expenseIds: List<String>,
)

/** Human label for a payment app (the "Pay with" chip caption). */
val PaymentApp.appLabel: String
    get() =
        when (this) {
            PaymentApp.VENMO -> "Venmo"
            PaymentApp.CASH_APP -> "Cash App"
            PaymentApp.PAYPAL -> "PayPal"
            PaymentApp.ZELLE -> "Zelle"
        }

/**
 * 15 · Settle a person, **one page** (design/src/screens-settle.jsx). Wired via SettlePersonRoute.
 *
 * Two sides, never netted (D-02): "Pay <peer>" ticks the expenses you owe them ([shares]); "<peer> paid
 * you" ticks the ones they owe you ([theirShares]) and records a payment from them. When both exist a
 * switch picks the side ([startReceived] picks the first one). The total sums live and stays editable.
 * On the pay side the payee's preferred handle is the highlighted default: "Pay with <app>" fires the
 * deep link ([onOpenApp]) then the confirm sheet records only on "Yes" ([onConfirmPaid]); "Mark as paid"
 * records directly ([onMarkPaid]). The received side records with [onRecordReceived]. Every callback
 * carries the ticked expense ids so the payment is confined to exactly those. The payments between the
 * two of you sit at the top, folded to the newest few.
 */
@Composable
fun SettlePersonScreen(
    peerName: String = "Andrew",
    currencyCode: String = "USD",
    shares: List<SettleShareUi> = DemoSettleShares,
    handles: List<PeerPaymentHandle> = DemoHandles,
    preferredApp: PaymentApp? = PaymentApp.VENMO,
    onBack: () -> Unit = {},
    onOpenApp: (amountSubunits: Long, app: PaymentApp, handle: String, expenseIds: List<String>) -> Unit = { _, _, _, _ -> },
    onConfirmPaid: (amountSubunits: Long, app: PaymentApp, expenseIds: List<String>) -> Unit = { _, _, _ -> },
    onMarkPaid: (amountSubunits: Long, expenseIds: List<String>) -> Unit = { _, _ -> },
    theirShares: List<SettleShareUi> = emptyList(),
    startReceived: Boolean = false,
    onRecordReceived: (amountSubunits: Long, expenseIds: List<String>) -> Unit = { _, _ -> },
    // Payments between you and this person. A party can change the total or remove it (mockup 9).
    payments: List<PaymentUi> = emptyList(),
    previewPayment: suspend (paymentId: String, newAmountSubunits: Long) -> PaymentPreviewUi = { _, _ -> PaymentPreviewUi() },
    onSavePayment: suspend (paymentId: String, newAmountSubunits: Long) -> String? = { _, _ -> null },
    onRemovePayment: (paymentId: String) -> Unit = {},
    // Payment proof (docs/features/payment-proof.md): the screenshot staged for the payment being recorded,
    // and the per-payment actions on the list.
    saving: Boolean = false,
    saveProblem: String? = null,
    proofModel: String? = null,
    onPickProof: () -> Unit = {},
    onRemoveStagedProof: () -> Unit = {},
    onAddProof: (PaymentUi) -> Unit = {},
    onRemoveProof: (PaymentUi) -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val clipboard = LocalClipboardManager.current
    val focusManager = LocalFocusManager.current
    val canPay = shares.isNotEmpty()
    val canReceive = theirShares.isNotEmpty()
    var receivedSide by remember(canPay, canReceive) { mutableStateOf(canReceive && (startReceived || !canPay)) }
    val active = if (receivedSide) theirShares else shares
    var checked by remember(active) { mutableStateOf(active.map { it.expenseId }.toSet()) }
    // Preferred handle first; that's the default selection and the highlighted way to pay.
    val ordered =
        remember(handles, preferredApp) {
            handles.sortedByDescending { it.app == preferredApp }
        }
    var selectedApp by remember(ordered) { mutableStateOf(ordered.firstOrNull()?.app) }
    var showAllMethods by remember { mutableStateOf(false) }
    var confirmFor by remember { mutableStateOf<ExternalPaymentAttempt?>(null) }
    val paymentSheets = rememberPaymentEditState()

    val checkedSum = active.filter { it.expenseId in checked }.sumOf { it.amountSubunits }
    val selectedIds = active.filter { it.expenseId in checked }.map { it.expenseId }
    // The editable total defaults to (and re-tracks) the checked sum; a manual edit sticks until the
    // next checkbox change. Capped at the checked sum: you can't pay more than you're settling.
    var amountText by remember { mutableStateOf(format2dp(checkedSum / 100.0)) }
    LaunchedEffect(checkedSum, receivedSide) { amountText = format2dp(checkedSum / 100.0) }
    val payAmount = amountTextToSubunits(amountText)
    val payValid = checked.isNotEmpty() && payAmount in 1..checkedSum
    val chosen = ordered.firstOrNull { it.app == selectedApp } ?: ordered.firstOrNull()
    val payLabel = "You pay $peerName"
    val receiveLabel = "$peerName paid you"

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
            EvTopBar("Settle with $peerName", subtitle = "in $currencyCode", navIcon = { EvIconButton(EvIcons.Back, onBack) })

            Column(
                Modifier
                    .weight(1f)
                    .background(c.surface)
                    .imeAndDoneBarPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Past payments first: a payment already recorded here is the first thing to check, and the
                // one place on this screen it can be changed.
                PaymentListSection(
                    payments,
                    currencyCode,
                    onOpen = { paymentSheets.action = it },
                    onOpenProof = { paymentSheets.viewingProof = it },
                    title = "Payments with $peerName",
                    collapsedCount = PAYMENTS_COLLAPSED,
                )
                if (confirmFor == null) saveProblem?.let { Text(it, color = c.danger) }
                if (active.isEmpty()) {
                    Text("Nothing to settle with $peerName.", color = c.ink2, fontSize = 14.sp)
                } else {
                    if (canPay && canReceive) {
                        EvSegmented(
                            options = listOf(payLabel, receiveLabel),
                            selected = if (receivedSide) receiveLabel else payLabel,
                            onSelect = { receivedSide = it == receiveLabel },
                        )
                    }
                    Text(
                        if (receivedSide) "Tick what $peerName paid you for." else "Tick what you're paying off.",
                        color = c.ink2,
                        fontSize = 12.sp,
                    )
                    ShareChecklist(active, checked, currencyCode) { id -> checked = if (id in checked) checked - id else checked + id }

                    // Editable total
                    EvCard(padded = true) {
                        Text(
                            if (receivedSide) "$peerName paid you" else "You're paying",
                            color = c.ink2,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        EvAmountInput(
                            text = amountText,
                            onTextChange = { amountText = it },
                            currency = currencyCode,
                            amountFontSize = 28.sp,
                            helper =
                                if (payAmount > checkedSum) {
                                    "Can't exceed the ${moneySubunits(checkedSum, currencyCode)} you're settling"
                                } else {
                                    "Applied to the ticked expenses, oldest first"
                                },
                            helperColor = if (payAmount > checkedSum) c.danger else c.ink2,
                        )
                    }

                    if (!receivedSide) {
                        if (handles.isEmpty()) {
                            Text(
                                "$peerName hasn't added a payment handle yet. Pay them however you like, then mark it paid here.",
                                color = c.ink2,
                                fontSize = 13.sp,
                            )
                        } else {
                            MethodPicker(
                                ordered = ordered,
                                selectedApp = selectedApp,
                                preferredApp = preferredApp,
                                peerName = peerName,
                                showAll = showAllMethods,
                                onChangeClick = { showAllMethods = true },
                                onPick = {
                                    selectedApp = it
                                    showAllMethods = false
                                },
                            )
                        }
                    }
                    PaymentProofTile(peerName, proofModel, onPick = onPickProof, onRemove = onRemoveStagedProof)
                }
            }

            // Actions
            if (active.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().background(c.page)) {
                    EvDivider()
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val clears = "the ticked ${if (selectedIds.size == 1) "expense" else "expenses"}"
                        if (receivedSide) {
                            EvButton(
                                "Record ${moneySubunits(payAmount.coerceAtLeast(0), currencyCode)} from $peerName",
                                { onRecordReceived(payAmount, selectedIds) },
                                enabled = payValid && !saving,
                            )
                            SettleCaption("This clears $clears $peerName owes you.")
                        } else {
                            chosen?.let { h ->
                                EvButton(
                                    "Pay ${moneySubunits(payAmount.coerceAtLeast(0), currencyCode)} with ${h.label}",
                                    {
                                        confirmFor = ExternalPaymentAttempt(h, currencyCode, payAmount, checkedSum, selectedIds)
                                        onOpenApp(payAmount, h.app, h.handle, selectedIds)
                                    },
                                    leadingIcon = EvIcons.Wallet,
                                    enabled = payValid && !saving,
                                )
                            }
                            EvButton(
                                "Mark as paid",
                                { onMarkPaid(payAmount, selectedIds) },
                                variant = if (chosen == null) ButtonVariant.Primary else ButtonVariant.Tonal,
                                enabled = payValid && !saving,
                            )
                            SettleCaption("${if (chosen != null) "Either one clears" else "This clears"} $clears with $peerName.")
                        }
                    }
                }
            }
        }

        // The amount uses a decimal pad, which has no return key on iOS.
        EvKeyboardDoneBar(
            onDone = { focusManager.clearFocus() },
            modifier = Modifier.align(Alignment.BottomCenter),
            visible = !paymentSheets.anyOpen && confirmFor == null,
        )

        PaymentEditOverlays(
            state = paymentSheets,
            currencyCode = currencyCode,
            preview = { p, amount -> previewPayment(p.id, amount) },
            onSave = { p, amount -> onSavePayment(p.id, amount) },
            onRemove = { p -> onRemovePayment(p.id) },
            onAddProof = onAddProof,
            onRemoveProof = onRemoveProof,
        )

        confirmFor?.let { attempt ->
            DeepLinkConfirmSheet(
                amountSubunits = attempt.amount,
                maxSubunits = attempt.ceiling,
                currency = attempt.currency,
                payeeName = peerName,
                handle = attempt.handle.handle,
                app = attempt.handle.label,
                saving = saving,
                saveProblem = saveProblem,
                onDismiss = { if (!saving) confirmFor = null },
                onYes = { paid -> onConfirmPaid(paid, attempt.handle.app, attempt.expenseIds) },
                onCopy = { clipboard.setText(AnnotatedString(attempt.handle.handle)) },
            )
        }
    }
}

/** The checkable expense list behind one side of the settle screen. */
@Composable
private fun ShareChecklist(
    shares: List<SettleShareUi>,
    checked: Set<String>,
    currencyCode: String,
    onToggle: (String) -> Unit,
) {
    val c = EvenlyTheme.colors
    EvCard {
        shares.forEachIndexed { i, s ->
            val on = s.expenseId in checked
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (i > 0) Modifier.topHairline(c.border) else Modifier)
                    .clickable { onToggle(s.expenseId) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                EvCheck(on)
                Column(Modifier.weight(1f)) {
                    Text(s.title, color = if (on) c.ink else c.ink3, style = MaterialTheme.typography.titleSmall)
                    if (s.date.isNotBlank()) Text(s.date, color = c.ink3, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    moneySubunits(s.amountSubunits, currencyCode),
                    color = if (on) c.ink else c.ink3,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = EvenlyTheme.monoFamily,
                )
            }
        }
    }
}

@Composable
private fun SettleCaption(text: String) {
    Text(
        text,
        color = EvenlyTheme.colors.ink3,
        fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    )
}

/**
 * The "how to pay" block. Collapsed, it shows only the highlighted default (the payee's preferred
 * handle) with a "Change" affordance; expanded, it shows every handle as a chip with the preferred one
 * starred. Keeps the common path to a single glance while the choice is one tap away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MethodPicker(
    ordered: List<PeerPaymentHandle>,
    selectedApp: PaymentApp?,
    preferredApp: PaymentApp?,
    peerName: String,
    showAll: Boolean,
    onChangeClick: () -> Unit,
    onPick: (PaymentApp) -> Unit,
) {
    val c = EvenlyTheme.colors
    val chosen = ordered.firstOrNull { it.app == selectedApp } ?: ordered.firstOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("How to pay", color = c.ink2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        if (!showAll && chosen != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.blueTint)
                    .clickable(enabled = ordered.size > 1, onClick = onChangeClick)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (chosen.app == preferredApp) {
                    EvIcon(EvIcons.Star, size = 16.dp, tint = c.credit)
                } else {
                    EvIcon(EvIcons.Wallet, size = 16.dp, tint = c.blueText)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (chosen.app == preferredApp) "$peerName's preferred · ${chosen.label}" else "Pay with ${chosen.label}",
                        color = c.blueText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(chosen.handle, color = c.ink2, fontSize = 12.sp, fontFamily = EvenlyTheme.monoFamily)
                }
                if (ordered.size > 1) Text("Change", color = c.blueText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ordered.forEach { h ->
                    EvParticipantChip(
                        h.label,
                        selected = h.app == selectedApp,
                        leading = { EvIcon(if (h.app == preferredApp) EvIcons.Star else EvIcons.Wallet, size = 15.dp) },
                        onClick = { onPick(h.app) },
                    )
                }
            }
            chosen?.let { Text(it.handle, color = c.ink3, fontSize = 12.sp, fontFamily = EvenlyTheme.monoFamily) }
        }
    }
}

internal val DemoSettleShares =
    listOf(
        SettleShareUi("e1", "Dinner at La Negra", "Wed, May 23", 2400),
        SettleShareUi("e2", "Cenote day trip", "Tue, May 22", 1800),
        SettleShareUi("e3", "Airport taxi", "Mon, May 21", 1450),
    )

internal val DemoHandles =
    listOf(
        PeerPaymentHandle(PaymentApp.VENMO, "Venmo", "@andrew-p"),
        PeerPaymentHandle(PaymentApp.CASH_APP, "Cash App", "\$andrewp"),
    )

@Preview
@Composable
private fun SettlePersonPreview() {
    EvenlyTheme { SettlePersonScreen() }
}

@Preview
@Composable
private fun SettlePersonBothSidesPreview() {
    EvenlyTheme {
        SettlePersonScreen(
            peerName = "Bob",
            shares = listOf(SettleShareUi("e1", "Groceries", "Nov 20", 5000)),
            theirShares = listOf(SettleShareUi("e2", "Concert tickets", "Nov 22", 10000)),
            startReceived = true,
            payments =
                listOf(
                    PaymentUi(
                        "s1",
                        payerName = "Bob",
                        byMe = false,
                        toMe = true,
                        payeeName = "You",
                        amountSubunits = 2000,
                        dateLabel = "Nov 23",
                    ),
                ),
        )
    }
}
