package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.core.time.localIsoDate
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.ChipVariant
import app.splitevenly.ui.components.EvAmountInput
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvChip
import app.splitevenly.ui.components.EvDivider
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvKeyboardDoneBar
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.components.EvProgress
import app.splitevenly.ui.components.EvSectionLabel
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvSkeleton
import app.splitevenly.ui.components.EvSkeletonRow
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.amountTextToSubunits
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentProofThumb
import app.splitevenly.ui.screen.settle.PaymentProofViewer
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.screen.settle.ProofConsentHost
import app.splitevenly.ui.screen.settle.rememberProofConsent
import app.splitevenly.ui.theme.EvenlyTheme
import coil3.compose.AsyncImage

enum class ExpenseDetailState { Loading, Content, Error }

data class DetailShareUi(
    val name: String,
    val owedSubunits: Long,
    val paidSubunits: Long,
    val remainingSubunits: Long,
    /** The part of [paidSubunits] that came out of extra money paid before. */
    val coveredSubunits: Long = 0L,
    val me: Boolean = false,
    val payer: Boolean = false,
    val userId: String = "",
    /** The viewer can record or edit this person's payments: the bill's payer on every row, anyone on their own. */
    val canRecord: Boolean = false,
    /** The part of an itemized bill nobody has claimed: shown as its own tile, since no one owes it yet. */
    val unclaimed: Boolean = false,
)

/** A receipt thumbnail (F5). [url] null = still uploading / unavailable; [isPdf] renders a file tile. */
data class ReceiptUi(
    val id: String,
    val url: String?,
    val isPdf: Boolean = false,
    /** "Added by Bob · Dec 27", in the viewer. */
    val addedLabel: String? = null,
    val mine: Boolean = true,
)

/**
 * An in-flight (or failed) receipt upload (D-22). Renders as a local thumbnail with a centered progress
 * ring; a failed one shows a retry/cancel affordance. [model] is what Coil loads (a `file://` path for
 * images, null for PDFs).
 */
data class ReceiptUploadUi(
    val id: String,
    val model: String?,
    val isPdf: Boolean,
    val fraction: Float,
    val failed: Boolean,
)

/** One activity-log entry (F5): a rendered sentence + a short relative stamp. */
data class HistoryUi(
    val text: String,
    val timeLabel: String,
)

/** 12 · Expense detail (design/src/screens-expense.jsx). */
@Composable
fun ExpenseDetailScreen(
    state: ExpenseDetailState = ExpenseDetailState.Content,
    title: String = "Dinner at La Negra",
    category: String = "Food & Drink",
    payerName: String = "Andrew",
    dateLabel: String = "May 23 · 8:40 PM",
    amountSubunits: Long = 9600,
    remainingSubunits: Long = 4800,
    currencyCode: String = "USD",
    splitLabel: String = "Split between 4 · even",
    splitRows: List<DetailShareUi> = DemoSplit,
    payments: List<PaymentUi> = emptyList(),
    receipts: List<ReceiptUi> = emptyList(),
    pendingUploads: List<ReceiptUploadUi> = emptyList(),
    historyEvents: List<HistoryUi> = DemoHistory,
    onRetryUpload: (String) -> Unit = {},
    onCancelUpload: (String) -> Unit = {},
    onDeleteReceipt: (String) -> Unit = {},
    // Receipts open in-app (ReceiptViewerScreen) — never handed off to an external browser. PDFs are
    // fetched + rasterized through these loaders, supplied by the Route wrapper.
    loadPdfPageCount: suspend (url: String) -> Int = { 0 },
    renderPdfPage: suspend (url: String, page: Int, widthPx: Int) -> ImageBitmap? = { _, _, _ -> null },
    onBack: () -> Unit = {},
    // Who the bill's debts are owed to, for the payment sheet's "You paid Andrew".
    paymentPayeeName: String = "",
    today: String = "",
    // The method this device used last, pre-picked in the payment sheet.
    defaultPaymentMethod: String? = null,
    // Record a payment from a row's person to the bill's payer. Returns the refusal, or null once saved.
    onRecordPayment: suspend (userId: String, entry: PaymentEntry) -> String? = { _, _ -> null },
    // Change a recorded payment's amount, method or date on this bill. Returns the refusal, or null once saved.
    onSavePayment: suspend (paymentId: String, entry: PaymentEntry) -> String? = { _, _ -> null },
    // The per-bill result of an entered amount, for the edit sheet's preview and ceiling hint.
    previewPayment: suspend (paymentId: String, newAmountSubunits: Long) -> PaymentPreviewUi = { _, _ -> PaymentPreviewUi() },
    // Remove a recorded payment entirely (void it); its balance is restored.
    onRemovePayment: (paymentId: String) -> Unit = {},
    // Payment proof: attach (or replace) a payment's screenshot, and take off one you added.
    onAddProof: (PaymentUi) -> Unit = {},
    onRemoveProof: (PaymentUi) -> Unit = {},
    onReload: () -> Unit = {},
    // Null hides the "Send feedback" button in the error state rather than rendering a dead one. It
    // used to be wired to an empty lambda, which is the dead end `ui/AGENTS.md` forbids.
    onSendFeedback: (() -> Unit)? = null,
    onEdit: () -> Unit = {},
    // Non-null only for an itemized ("Split the bill") expense — renders a prominent "claim or edit your
    // items" button under the split, the durable way into the claim screen once the home card is gone.
    onClaimItems: (() -> Unit)? = null,
    // Itemized only: the top-bar "Edit bill" opens Route.SplitBill; a plain expense gets "Edit expense" → onEdit.
    onEditBill: (() -> Unit)? = null,
    billPick: BillPickUi? = null, // item progress for the "Who ordered what" card beside onClaimItems
    // Opens an itemized bill's QR / share-link sheet from the top bar.
    onShareItems: () -> Unit = {},
    onFocusItem: (String) -> Unit = {},
    onShareSplit: (() -> Unit)? = null, // a quick split's even bill: the link is how friends see their share
    // Track F one-sided nudge: this device's split edit was superseded by a newer one while it was behind.
    // Shows a dismissible banner inviting the author to review the current split (never a two-sided card).
    supersededNotice: Boolean = false,
    onDismissSupersededNotice: () -> Unit = {},
    deleteBody: String = DELETE_BILL_BODY,
    moderation: BillModerationUi = BillModerationUi(),
    onDelete: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var confirmDelete by remember { mutableStateOf(false) }
    // The row whose payment sheet is open, then the payment being edited from its History.
    var recordFor by remember { mutableStateOf<DetailShareUi?>(null) }
    var editingPayment by remember { mutableStateOf<PaymentUi?>(null) }
    // Index of the receipt the in-app viewer is showing, or null when it's closed.
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    var viewingProof by remember { mutableStateOf<PaymentUi?>(null) }
    val proofPayments = payments.filter { it.hasProof }
    val split = orderSplitRows(splitRows)
    val (unclaimedRows, people) = split.partition { it.unclaimed }
    // Tapping empty space anywhere on the page drops focus from the comment field (and hides the
    // keyboard). Child clickables consume their own taps, so only taps on blank areas reach this.
    val focusManager = LocalFocusManager.current

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
            EvTopBarDetail(
                title = if (state == ExpenseDetailState.Content) title else "",
                sub = if (state == ExpenseDetailState.Content) category.ifBlank { null } else null,
                onBack = onBack,
                // An itemized bill's "Edit bill" (prices, tax, tip) is rare next to picking, so it lives up
                // here and the summary-card slot goes to the "Who ordered what" card.
                onEdit = if (state == ExpenseDetailState.Content) onEditBill else null,
                onShare = if (state == ExpenseDetailState.Content && onClaimItems != null) onShareItems else null,
                onShowName = moderation.onShowName,
                menu = { if (state == ExpenseDetailState.Content) BillMoreMenu(moderation) },
            )
            when (state) {
                ExpenseDetailState.Loading -> {
                    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        EvSkeleton(height = 132.dp, radius = 16.dp)
                        EvSkeleton(width = 140.dp, height = 14.dp)
                        EvSkeletonRow()
                        EvSkeletonRow()
                        EvSkeletonRow()
                    }
                }

                ExpenseDetailState.Error -> {
                    ErrorContent(onReload = onReload, onSendFeedback = onSendFeedback)
                }

                ExpenseDetailState.Content -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures(onTap = {
                                    focusManager.clearFocus()
                                })
                            }.verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // Track F one-sided nudge — the author's split edit was superseded by a newer one while
                        // this device was behind. A calm, dismissible "review?" prompt; never a two-sided card.
                        if (supersededNotice) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(c.warningTint)
                                    .border(1.dp, c.warning.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                EvIcon(EvIcons.Info, size = 16.dp, tint = c.warning, modifier = Modifier.padding(top = 2.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("Your change was superseded", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "The split changed again while your edit was offline, so a newer version was kept. Review the current split below.",
                                        color = c.ink2,
                                        fontSize = 14.sp,
                                    )
                                }
                                EvIconButton(EvIcons.Close, onDismissSupersededNotice, tint = c.ink3, size = 16.dp)
                            }
                        }
                        // header card — the expense total is the headline; your personal stake is the band below
                        // it (what you actually track), and the group-wide remainder is demoted to that band's caption.
                        EvCard(padded = true) {
                            val myRow = split.firstOrNull { it.me }
                            val iPaid = myRow?.payer == true
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column {
                                    Text(moneySubunits(amountSubunits, currencyCode), style = EvenlyTheme.amounts.hero, color = c.ink)
                                    Text("total expense", color = c.ink2, fontSize = 13.5.sp, modifier = Modifier.padding(top = 2.dp))
                                }
                                if (category.isNotBlank()) {
                                    EvChip(
                                        category.substringBefore(" "),
                                        variant = ChipVariant.Blue,
                                        leadingIcon = EvIcons.Food,
                                        large = true,
                                    )
                                }
                            }
                            billPick?.repairs?.takeIf { it.isNotEmpty() }?.let { repairs ->
                                Text(repairs.joinToString(", ") { it.label } + " not counted yet", color = c.danger, fontSize = 14.5.sp)
                            }
                            PersonalStatusBand(
                                split = split,
                                currencyCode = currencyCode,
                                partialBill = billPick?.needsAttention == true,
                                modifier = Modifier.padding(top = 14.dp),
                            )
                            EvDivider(Modifier.padding(vertical = 14.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    EvAvatar(payerName, me = iPaid, size = AvatarSize.Sm)
                                    PaidByText(payerName, iPaid, moderation.addedBy)
                                }
                                Text(dateLabel, color = c.ink2, fontSize = 13.5.sp)
                            }
                            if (onEditBill == null) {
                                EvButton(
                                    "Edit expense",
                                    onEdit,
                                    modifier = Modifier.padding(top = 14.dp),
                                    variant = ButtonVariant.Secondary,
                                    leadingIcon = EvIcons.Edit,
                                )
                            }
                        }

                        // Itemized bill: picking is the frequent action here, so it sits right under the money.
                        onClaimItems?.let { open ->
                            if (billPick != null) {
                                BillPickCard(billPick, open, onFocusItem, onEditBill ?: onEdit)
                            } else {
                                EvButton("Pick your items", open, variant = ButtonVariant.Tonal, leadingIcon = EvIcons.Receipt)
                            }
                        }
                        onShareSplit?.let { EvButton("Share the link", it, variant = ButtonVariant.Tonal, leadingIcon = EvIcons.Share) }

                        // receipts
                        // Payment screenshots sit beside the receipt (docs/features/payment-proof.md): one card
                        // answers "what's attached to this bill?", each labelled with who paid and how much.
                        val hasReceipts = receipts.isNotEmpty() || pendingUploads.isNotEmpty()
                        if (hasReceipts || proofPayments.isNotEmpty()) {
                            EvCard(Modifier.fillMaxWidth(), padded = true) {
                                Text(
                                    when {
                                        hasReceipts && proofPayments.isNotEmpty() -> "Receipt & payments"
                                        hasReceipts -> "Receipt"
                                        else -> "Payment screenshots"
                                    },
                                    color = c.ink,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                moderation.photoNote?.let { Text(it, color = c.ink2, fontSize = 14.5.sp) }
                                Row(
                                    Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    receipts.forEachIndexed { i, r -> ReceiptThumb(r, onClick = { viewerIndex = i }) }
                                    // In-flight uploads render right after the published ones, each with its own ring.
                                    pendingUploads.forEach { u ->
                                        UploadingThumb(u, onRetry = { onRetryUpload(u.id) }, onCancel = { onCancelUpload(u.id) })
                                    }
                                    if (hasReceipts && proofPayments.isNotEmpty()) {
                                        Box(Modifier.width(1.dp).height(108.dp).background(c.border))
                                    }
                                    proofPayments.forEach { p ->
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            PaymentProofThumb(
                                                url = p.proofUrl,
                                                uploadingModel = p.proofUploadingModel,
                                                onOpen = { viewingProof = p },
                                                onAdd = null,
                                                width = 72.dp,
                                                height = 92.dp,
                                            )
                                            Text(
                                                "${p.payerName} · ${moneySubunits(p.amountSubunits, currencyCode)}",
                                                color = c.ink2,
                                                fontSize = 12.5.sp,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (moderation.hiddenPhotos > 0) {
                            EvCard(Modifier.fillMaxWidth(), padded = true) {
                                Text("${photoCount(moderation.hiddenPhotos)} hidden", style = EvenlyTheme.text.itemTitle)
                                Text("Added by someone you blocked", color = c.ink2, fontSize = 14.5.sp)
                            }
                        }

                        // split breakdown
                        Column {
                            EvSectionLabel(splitLabel)
                            billPick?.repairs?.takeIf { it.isNotEmpty() }?.let { repairs ->
                                Text(repairs.joinToString(", ") { it.label } + " not counted yet", color = c.danger, fontSize = 14.5.sp)
                            }
                            unclaimedRows.forEach { UnclaimedTile(it.owedSubunits, currencyCode) }
                            if (unclaimedRows.isNotEmpty() && people.isNotEmpty()) Spacer(Modifier.height(10.dp))
                            if (people.isNotEmpty()) {
                                EvCard {
                                    people.forEachIndexed { i, s ->
                                        val divider = if (i > 0) Modifier.topHairline(c.border) else Modifier
                                        // Your own row is marked by a 4dp blue rail only. A full-row tint hid the blue
                                        // "left" chip on your row, so everything else matches the other rows.
                                        val railColor = c.blueText
                                        val mineRail =
                                            if (s.me) {
                                                Modifier.drawBehind {
                                                    drawRect(railColor, size = Size(4.dp.toPx(), size.height))
                                                }
                                            } else {
                                                Modifier
                                            }
                                        // A cent split three ways leaves someone at zero. "Paid $0.00 of $0.00" with a tick
                                        // would claim a payment nobody made, so they get a plain share line too.
                                        val owesNothing = s.owedSubunits == 0L && s.paidSubunits == 0L
                                        if (s.payer || owesNothing) {
                                            // The bill-fronter can't owe themselves, so the debt/progress/"settled"
                                            // machinery is just noise here — drop it. Show only who paid and their share.
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .then(divider)
                                                    .then(mineRail)
                                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                EvAvatar(s.name, me = s.me, size = AvatarSize.Sm)
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        buildAnnotatedString {
                                                            withStyle(
                                                                SpanStyle(fontWeight = FontWeight.SemiBold),
                                                            ) { append(if (s.me) "You" else capitalizeName(s.name)) }
                                                        },
                                                        color = c.ink,
                                                        fontSize = 15.sp,
                                                    )
                                                    if (s.payer) Text("Paid the bill", color = c.ink3, fontSize = 13.5.sp)
                                                }
                                                if (s.owedSubunits > 0 || !s.payer) {
                                                    Column(horizontalAlignment = Alignment.End) {
                                                        Text(
                                                            moneySubunits(s.owedSubunits, currencyCode),
                                                            color = c.ink,
                                                            fontSize = 15.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            fontFamily = EvenlyTheme.monoFamily,
                                                        )
                                                        Text("share", color = c.ink3, fontSize = 12.5.sp)
                                                    }
                                                }
                                            }
                                        } else {
                                            // A participant who actually owes: name + what's left, a progress bar, and
                                            // (for your own share) an inline settle action. Green once fully settled.
                                            val cleared = s.remainingSubunits == 0L
                                            // The whole row opens this person's payments, not just the chip: testers
                                            // tapped the name and got nothing (docs/features/feedback-round-nov-2026.md
                                            // W2). The chip stays as the visual cue. Rows you can't record on stay inert.
                                            val openPayments =
                                                if (s.canRecord) {
                                                    Modifier.clickable(
                                                        role = Role.Button,
                                                        onClickLabel =
                                                            if (s.me) {
                                                                "Record your payment"
                                                            } else {
                                                                "Record a payment for ${capitalizeName(
                                                                    s.name,
                                                                )}"
                                                            },
                                                    ) {
                                                        focusManager.clearFocus()
                                                        recordFor = s
                                                    }
                                                } else {
                                                    Modifier
                                                }
                                            val rowMod =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .then(divider)
                                                    .then(mineRail)
                                                    .then(openPayments)
                                                    .padding(horizontal = 16.dp, vertical = 14.dp)
                                            Row(
                                                rowMod,
                                                verticalAlignment = Alignment.Top,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                EvAvatar(s.name, me = s.me, size = AvatarSize.Sm)
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                                    Row(
                                                        Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.Top,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Text(
                                                            buildAnnotatedString {
                                                                withStyle(
                                                                    SpanStyle(fontWeight = FontWeight.SemiBold),
                                                                ) { append(if (s.me) "You" else capitalizeName(s.name)) }
                                                            },
                                                            color = c.ink,
                                                            fontSize = 15.sp,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                        val balance =
                                                            when {
                                                                cleared -> "settled"
                                                                else -> moneySubunits(s.remainingSubunits, currencyCode) + " left"
                                                            }
                                                        if (s.canRecord) {
                                                            BalanceChip(balance, cleared = cleared) { recordFor = s }
                                                        } else {
                                                            Text(
                                                                balance,
                                                                color =
    if (cleared) c.settled else c.ink,
                                                                fontSize = 15.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                fontFamily = EvenlyTheme.monoFamily,
                                                            )
                                                        }
                                                    }
                                                    EvProgress(
                                                        if (s.owedSubunits >
                                                            0
                                                        ) {
                                                            (s.paidSubunits.toFloat() / s.owedSubunits).coerceIn(0f, 1f)
                                                        } else {
                                                            0f
                                                        },
                                                        Modifier.fillMaxWidth(),
                                                        fill =
                                                            if (cleared) {
                                                                c.settled
                                                            } else {
                                                                c.blue
                                                            },
                                                        track =
                                                            if (cleared) {
                                                                c.settledTint2
                                                            } else {
                                                                c.blueTint2
                                                            },
                                                    )
                                                    Row(
                                                        Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        Text(
                                                            "Paid ${moneySubunits(
                                                                s.paidSubunits,
                                                                currencyCode,
                                                            )} of ${moneySubunits(s.owedSubunits, currencyCode)}",
                                                            color = c.ink3,
                                                            fontSize = 13.5.sp,
                                                            fontFamily = EvenlyTheme.monoFamily,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                    }
                                                    if (s.coveredSubunits > 0L) {
                                                        val part =
                                                            if (s.coveredSubunits == s.paidSubunits) {
                                                                "This"
                                                            } else {
                                                                "${moneySubunits(s.coveredSubunits, currencyCode)} of this"
                                                            }
                                                        Text(
                                                            "$part came from extra " +
                                                                "${if (s.me) "you" else capitalizeName(s.name)} paid before",
                                                            color = c.ink2,
                                                            fontSize = 13.5.sp,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Collapsible(
                            "History",
                            EvIcons.History,
                            "${historyEvents.size} ${if (historyEvents.size == 1) "event" else "events"}",
                        ) {
                            if (historyEvents.isEmpty()) {
                                Text("No activity recorded yet.", color = c.ink2, fontSize = 13.5.sp)
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    historyEvents.forEach { ev ->
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.Top,
                                        ) {
                                            Text(
                                                ev.text,
                                                color = c.ink2,
                                                fontSize = 13.5.sp,
                                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                            )
                                            Text(ev.timeLabel, color = c.ink3, fontSize = 13.5.sp)
                                        }
                                    }
                                }
                            }
                        }
                        EvButton(
                            "Delete bill",
                            onClick = { confirmDelete = true },
                            variant = ButtonVariant.Danger,
                            leadingIcon = EvIcons.Trash,
                        )
                        Box(Modifier.height(8.dp))
                    }
                }
            }
        }
        // The comment field is multi-line, so its return key adds a line instead of closing the keyboard.
        EvKeyboardDoneBar(
            onDone = { focusManager.clearFocus() },
            modifier = Modifier.align(Alignment.BottomCenter),
            visible = viewerIndex == null && !confirmDelete && recordFor == null && editingPayment == null,
        )
        viewerIndex?.let { idx ->
            ReceiptViewerScreen(
                receipts = receipts.map { ViewerReceipt(it.id, it.url, it.isPdf, it.addedLabel, reportable = !it.mine) },
                initialIndex = idx,
                loadPdfPageCount = loadPdfPageCount,
                renderPdfPage = renderPdfPage,
                onClose = { viewerIndex = null },
                onDeleteReceipt = { receiptId ->
                    viewerIndex = null
                    onDeleteReceipt(receiptId)
                },
                onReport = moderation.onReportPhoto,
            )
        }
    }

    if (confirmDelete) {
        EvSheetScaffold(onDismiss = { confirmDelete = false }) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(c.dangerTint),
                    contentAlignment = Alignment.Center,
                ) {
                    EvIcon(EvIcons.Trash, size = 25.dp, tint = c.danger)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Delete this bill?", color = c.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(
                        deleteBody,
                        color = c.ink2,
                        fontSize = 14.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 5.dp),
                    )
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EvButton("Delete bill", onDelete, variant = ButtonVariant.Danger, leadingIcon = EvIcons.Trash)
                    EvButton("Cancel", { confirmDelete = false }, Modifier.fillMaxWidth(), variant = ButtonVariant.Text)
                }
            }
        }
    }

    // "210 left ›" on a row: record a payment and see that person's History in one sheet.
    // Read the row live, not the snapshot taken on tap: a payment edited or cancelled from History moves
    // what's left while this sheet is still open underneath.
    recordFor?.let { tapped ->
        val row = split.firstOrNull { it.userId == tapped.userId } ?: tapped
        RecordPaymentSheet(
            person = BillPaymentPersonUi(row.userId, row.name, row.me, row.owedSubunits, row.remainingSubunits),
            payeeName = paymentPayeeName,
            currencyCode = currencyCode,
            history = payments.filter { it.fromUserId == row.userId },
            defaultMethod = defaultPaymentMethod,
            today = today,
            onRecord = { entry -> onRecordPayment(row.userId, entry) },
            onEditPayment = { editingPayment = it },
            onDismiss = { recordFor = null },
            onOpenProof = { viewingProof = it },
            onAddProof = onAddProof,
        )
    }

    val replaceConsent = rememberProofConsent()
    viewingProof?.let { p ->
        // Re-read from the live list so a removal or a finished upload shows at once.
        val live = payments.firstOrNull { it.id == p.id } ?: p
        PaymentProofViewer(
            payment = live,
            currencyCode = currencyCode,
            onClose = { viewingProof = null },
            onReport = { moderation.onReportProof(live) },
            onRemove =
                if (live.proofMine) {
                    {
                        viewingProof = null
                        onRemoveProof(live)
                    }
                } else {
                    null
                },
            onReplace =
                if (live.canEdit) {
                    {
                        viewingProof = null
                        replaceConsent.ask { onAddProof(live) }
                    }
                } else {
                    null
                },
        )
    }

    editingPayment?.let { p ->
        val row = split.firstOrNull { it.userId == p.fromUserId }
        EditBillPaymentSheet(
            payment = p,
            shareSubunits = row?.owedSubunits ?: 0L,
            leftBeforeSubunits = row?.remainingSubunits ?: 0L,
            currencyCode = currencyCode,
            today = today,
            paymentDate = localIsoDate(p.settledAt),
            preview = { amount -> previewPayment(p.id, amount) },
            onSave = { entry -> onSavePayment(p.id, entry) },
            onCancelPayment = { onRemovePayment(p.id) },
            onDismiss = { editingPayment = null },
        )
    }
    ProofConsentHost(replaceConsent)
}

/**
 * Your personal stake in this expense, surfaced right under the total because it's what you actually
 * track (priorities 1–2: what you still owe, what you've paid). Two viewer-relative shapes:
 *  - **participant** → "You still owe $X" + "Paid Y of your share";
 *  - **payer** → "You're owed back $X" + "Collected Y of total" — the only time settle-up is about *you*.
 * Fully done collapses to a calm settled state. Color tracks the balance: calm blue while there's still
 * something owed/owing, calm green once it's fully settled (a deliberate, owner-approved exception to the
 * house "never green" rule, scoped to settle-up states). Renders nothing when the viewer has no share
 * (e.g. an outside-payer expense) or there's nothing to collect (solo).
 */
@Composable
private fun PersonalStatusBand(
    split: List<DetailShareUi>,
    currencyCode: String,
    modifier: Modifier = Modifier,
    partialBill: Boolean = false,
) {
    val c = EvenlyTheme.colors
    val state = personalBand(split, currencyCode, partialBill) ?: return
    // Owing → calm blue (action); owed to you and fully settled → green.
    val accent =
        if (state.done || state.owedToYou) c.settled else c.blue
    val fill =
        if (state.done || state.owedToYou) c.settledTint else c.blueTint
    val track =
        if (state.done || state.owedToYou) c.settledTint2 else c.blueTint2
    // Keep the semantic accent on the progress bar, but do not use the deep fill-blue for prominent
    // text on a dark tinted surface. The state is already explicit in the label, so white is clearer.
    val prominentContent = if (c.isDark && !state.done) c.onAccent else accent
    val bandShape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(bandShape)
            .background(fill)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.done) EvIcon(EvIcons.Check, size = 16.dp, tint = prominentContent)
                Text(state.label, color = prominentContent, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            }
            state.amount?.let {
                Text(it, color = prominentContent, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, fontFamily = EvenlyTheme.monoFamily)
            }
        }
        // Contrast bar: a tint-2 track + accent fill, legible on the band.
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(track),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(state.fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(99.dp))
                    .background(accent),
            )
        }
        Text(state.caption, color = c.ink2, fontSize = 13.5.sp, fontFamily = EvenlyTheme.monoFamily)
    }
}

/** The part of the bill nobody has picked. Drawn apart from the people card because no one owes or pays it yet. */
@Composable
private fun UnclaimedTile(amountSubunits: Long, currencyCode: String) {
    val c = EvenlyTheme.colors
    val dash = c.borderStrong
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val stroke = 1.5.dp.toPx()
                drawRoundRect(
                    color = dash,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(16.dp.toPx()),
                    style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))),
                )
            }.semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Unclaimed", color = c.ink2, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(
            moneySubunits(amountSubunits, currencyCode),
            color = c.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = EvenlyTheme.monoFamily,
        )
    }
}

/** Unclaimed leads, since it is what still needs doing. Then you, the people with a share, and anyone at zero. */
internal fun orderSplitRows(rows: List<DetailShareUi>): List<DetailShareUi> =
    rows.sortedWith(compareBy({ !it.unclaimed }, { !it.me }, { it.owedSubunits == 0L }))

internal data class BandState(
    val label: String,
    val amount: String?,
    val fraction: Float,
    val caption: String,
    val done: Boolean,
    val owedToYou: Boolean = false,
)

/**
 * What the viewer's band says, or null for no band. Unclaimed items are left out of what the payer is owed,
 * matching Home, but they keep the bill from reading as fully paid back. [partialBill] means some items are
 * still open or held for repair, so neither side's total is final.
 */
internal fun personalBand(
    split: List<DetailShareUi>,
    currencyCode: String,
    partialBill: Boolean = false,
): BandState? {
    val myRow = split.firstOrNull { it.me } ?: return null
    if (!myRow.payer) {
        if (myRow.owedSubunits == 0L) return null
        val done = myRow.remainingSubunits == 0L && !partialBill
        val paid = moneySubunits(myRow.paidSubunits, currencyCode)
        return BandState(
            label = if (done) "You're all settled up" else if (partialBill) "You owe so far" else "You still owe",
            amount = if (done) null else moneySubunits(myRow.remainingSubunits, currencyCode),
            fraction = myRow.paidSubunits.toFloat() / myRow.owedSubunits,
            caption = "Paid $paid of your ${moneySubunits(myRow.owedSubunits, currencyCode)} share",
            done = done,
        )
    }
    val debtors = split.filterNot { it.payer || it.unclaimed }
    val owed = debtors.sumOf { it.owedSubunits }
    if (owed == 0L) return null // Solo, or nobody else has claimed anything yet.
    val remaining = debtors.sumOf { it.remainingSubunits }
    val collected = owed - remaining
    val waiting = remaining == 0L && (partialBill || split.any { it.unclaimed })
    val done = remaining == 0L && !waiting
    return BandState(
        label =
            when {
                waiting -> "Waiting for item picks"
                done -> "Everyone paid you back"
                partialBill -> "You're owed back so far"
                else -> "You're owed back"
            },
        amount = if (remaining == 0L) null else moneySubunits(remaining, currencyCode),
        fraction = collected.toFloat() / owed,
        caption = "Collected ${moneySubunits(collected, currencyCode)} of ${moneySubunits(owed, currencyCode)}",
        done = done,
        owedToYou = remaining > 0L,
    )
}

@Composable
private fun EvTopBarDetail(
    title: String,
    sub: String?,
    onBack: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onShowName: (() -> Unit)? = null,
    menu: @Composable () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    Column(Modifier.fillMaxWidth().background(c.page)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EvIconButton(EvIcons.Back, onBack)
            Column(Modifier.weight(1f)) {
                if (title.isNotEmpty()) Text(title, color = c.ink, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) Text(sub, color = c.ink2, fontSize = 13.5.sp)
                onShowName?.let {
                    Text("Show name", Modifier.clickable(onClick = it).padding(vertical = 4.dp), color = c.blueText, fontSize = 14.5.sp)
                }
            }
            onShare?.let { EvIconButton(EvIcons.Share, it, label = "Share the bill") }
            // Filled pill rather than a plain text button: as plain blue text it was easy to miss.
            onEdit?.let { EvButton("Edit", it, variant = ButtonVariant.Primary, leadingIcon = EvIcons.Edit, small = true) }
            menu()
        }
        EvDivider()
    }
}

@Composable
private fun Collapsible(
    title: String,
    icon: ImageVector,
    sub: String,
    content: @Composable () -> Unit,
) {
    val c = EvenlyTheme.colors
    var open by remember { mutableStateOf(false) }
    EvCard {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    open = !open
                }.padding(
                    horizontal = 16.dp,
                    vertical = 14.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EvIcon(icon, size = 20.dp, tint = c.ink2)
            Text(title, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(sub, color = c.ink2, fontSize = 13.5.sp)
            EvIcon(if (open) EvIcons.ChevU else EvIcons.ChevD, size = 16.dp, tint = c.ink3)
        }
        if (open) {
            Box(Modifier.topHairline(c.border).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp)) {
                content()
            }
        }
    }
}

/** A single receipt thumbnail: image via Coil, or a file tile for PDFs / not-yet-resolved URLs. */
@Composable
private fun ReceiptThumb(
    receipt: ReceiptUi,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    val box =
        Modifier
            .size(
                width = 84.dp,
                height = 108.dp,
            ).clip(shape)
            .background(c.surface)
            .border(1.dp, c.border, shape)
            .clickable(onClick = onClick)
    if (receipt.isPdf || receipt.url == null) {
        Column(box, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            EvIcon(EvIcons.Receipt, size = 22.dp, tint = c.ink3)
            Text(
                if (receipt.isPdf) "PDF" else "receipt",
                color = c.ink3,
                fontSize = 11.5.sp,
                fontFamily = EvenlyTheme.monoFamily,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    } else {
        AsyncImage(
            model = receipt.url,
            contentDescription = "Receipt",
            modifier = box,
            contentScale = ContentScale.Crop,
        )
    }
}

/**
 * A receipt that's still uploading (or has failed): the local thumbnail with a centered determinate
 * progress ring over a scrim. A failed upload swaps the ring for a tap-to-retry alert + a corner cancel.
 */
@Composable
private fun UploadingThumb(
    upload: ReceiptUploadUi,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    val box =
        Modifier
            .size(width = 84.dp, height = 108.dp)
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.border, shape)
    Box(box, contentAlignment = Alignment.Center) {
        // Base thumbnail: the local image, or a file glyph for PDFs.
        if (upload.isPdf || upload.model == null) {
            EvIcon(EvIcons.Receipt, size = 22.dp, tint = c.ink3)
        } else {
            AsyncImage(
                model = upload.model,
                contentDescription = "Receipt",
                modifier = Modifier.fillMaxSize().clip(shape),
                contentScale = ContentScale.Crop,
            )
        }
        // Dim scrim so the ring/percent reads over any image.
        Box(Modifier.fillMaxSize().background(c.ink.copy(alpha = 0.35f)))
        if (upload.failed) {
            Column(
                Modifier.fillMaxSize().clickable(onClick = onRetry),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                EvIcon(EvIcons.Reload, size = 20.dp, tint = androidx.compose.ui.graphics.Color.White)
                Text(
                    "Retry",
                    color = androidx.compose.ui.graphics.Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // Corner cancel.
            Box(
                Modifier
                    .align(
                        Alignment.TopEnd,
                    ).padding(
                        4.dp,
                    ).size(22.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(c.ink.copy(alpha = 0.55f))
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                EvIcon(EvIcons.Close, size = 13.dp, tint = androidx.compose.ui.graphics.Color.White)
            }
        } else {
            CircularProgressIndicator(
                progress = { upload.fraction },
                modifier = Modifier.size(34.dp),
                color = androidx.compose.ui.graphics.Color.White,
                trackColor =
                    androidx.compose.ui.graphics.Color.White
                        .copy(alpha = 0.3f),
                strokeWidth = 3.dp,
            )
            Text(
                "${(upload.fraction * 100).toInt()}%",
                color = androidx.compose.ui.graphics.Color.White,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = EvenlyTheme.monoFamily,
            )
        }
    }
}

@Composable
private fun ErrorContent(
    onReload: () -> Unit,
    onSendFeedback: (() -> Unit)?,
) {
    val c = EvenlyTheme.colors
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(c.dangerTint), contentAlignment = Alignment.Center) {
            EvIcon(EvIcons.Alert, size = 30.dp, tint = c.danger)
        }
        Text("Couldn't load this expense", color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(
            "Something went wrong on our side. Check your connection and try again.",
            color = c.ink2,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 240.dp),
        )
        Column(
            Modifier.widthIn(max = 240.dp).padding(top = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EvButton("Reload", onReload, leadingIcon = EvIcons.Reload)
            onSendFeedback?.let {
                EvButton("Send feedback", it, variant = ButtonVariant.Text, leadingIcon = EvIcons.Mail)
            }
        }
    }
}

private val DemoSplit =
    listOf(
        DetailShareUi("You", owedSubunits = 2400, paidSubunits = 0, remainingSubunits = 2400, me = true),
        DetailShareUi("Andrew", owedSubunits = 2400, paidSubunits = 2400, remainingSubunits = 0, payer = true),
        DetailShareUi("Bob", owedSubunits = 2400, paidSubunits = 0, remainingSubunits = 2400),
        DetailShareUi("Maya", owedSubunits = 2400, paidSubunits = 1600, remainingSubunits = 800),
    )

private val DemoHistory =
    listOf(
        HistoryUi("Andrew added this expense", "May 23"),
        HistoryUi("Maya commented", "2h"),
        HistoryUi("You settled a share", "1h"),
    )

@Preview
@Composable
private fun ExpenseDetailPreview() {
    EvenlyTheme { ExpenseDetailScreen() }
}

@Preview
@Composable
private fun ExpenseDetailPreviewDarkMode() {
    EvenlyTheme(darkTheme = true) { ExpenseDetailScreen() }
}
