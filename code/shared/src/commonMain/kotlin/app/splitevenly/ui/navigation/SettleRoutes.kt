package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.localToday
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.domain.settlement.NewSettlement
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.domain.settlement.buildDeepLink
import app.splitevenly.platform.UrlOpener
import app.splitevenly.ui.screen.group.dayLabel
import app.splitevenly.ui.screen.settle.PeerPaymentHandle
import app.splitevenly.ui.screen.settle.SettlePersonScreen
import app.splitevenly.ui.screen.settle.SettleShareUi
import app.splitevenly.ui.screen.settle.appLabel
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Settle a person, wired. Either direction: what the current user owes the peer ("Pay <peer>") or what
 * the peer owes them ("<peer> paid you", a payment from the peer to the viewer; [received] opens on that
 * side). Each side lists only its own direction's lines, so the amount equals that Balances row (D-02).
 * [SettlementRepository.applySettlement] spreads the payment across the ticked lines oldest-first. The pay
 * side lists the payee's real payment handles; "Open in <app>" fires the deep link (or copies the
 * fallback) and the confirm sheet records only once the user confirms it went through.
 */
@OptIn(ExperimentalTime::class)
@Composable
fun SettlePersonRoute(
    groupId: String,
    peerUserId: String,
    onBack: () -> Unit,
    onSettled: () -> Unit,
    received: Boolean = false,
    settlementCurrency: String? = null,
) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val settlements = koinInject<SettlementRepository>()
    val auth = koinInject<AuthSession>()
    val urlOpener = koinInject<UrlOpener>()

    val gid = remember(groupId) { GroupId(groupId) }
    val peerId = remember(peerUserId) { UserId(peerUserId) }
    val items by remember(gid) { expenses.observeOutstandingItems(gid) }.collectAsStateWithLifecycle(emptyList())
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val allPayments by remember(gid) { settlements.observeSettlements(gid) }.collectAsStateWithLifecycle(emptyList())
    val coveredTitles by remember(gid) { settlements.observeCoveredExpenseTitles(gid) }.collectAsStateWithLifecycle(emptyMap())
    val scope = rememberCoroutineScope()
    val today = remember { Clock.System.localToday() }
    val proofs = rememberPaymentProofs(gid, userId)
    val stagedProof = rememberStagedProof(proofs)

    val peer = members.firstOrNull { it.userId == peerId }
    val peerName = peer?.displayName ?: "Someone"
    val currency = settlementCurrency ?: group?.baseCurrency ?: "USD"
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    // What the current user still owes this peer, per expense (oldest first): the checkable settle list.
    val shares =
        items
            .filter { it.debtorUserId == userId && it.creditorUserId == peerId && it.currency == currency }
            .map { SettleShareUi(it.expenseId.value, it.title, dayLabel(it.expenseDate, today), it.remainingSubunits) }
    // And the other direction, for "<peer> paid you". Never netted against [shares].
    val theirShares =
        items
            .filter { it.debtorUserId == peerId && it.creditorUserId == userId && it.currency == currency }
            .map { SettleShareUi(it.expenseId.value, it.title, dayLabel(it.expenseDate, today), it.remainingSubunits) }
    // The payee's real handles drive the "Pay with" choices; their preferred one is highlighted.
    val handles =
        if (currency != "USD") {
            emptyList()
        } else {
            PaymentApp.entries.mapNotNull { app ->
                peer?.paymentHandles?.get(app)?.let { PeerPaymentHandle(app, app.appLabel, it) }
            }
        }

    /**
     * Records the payment, confined to the ticked expenses, optionally noting a confirmed deep link.
     * [fromPeer] flips the direction: the peer paid the viewer.
     */
    fun record(
        amount: Long,
        app: PaymentApp?,
        linkConfirmed: Boolean,
        expenseIds: List<String>,
        fromPeer: Boolean = false,
    ) {
        val me = userId ?: return
        if (saving || amount <= 0 || expenseIds.isEmpty()) return
        saving = true
        problem = null
        scope.launch {
            try {
                val currentShares = if (fromPeer) theirShares else shares
                if (expenseIds.any { id -> currentShares.none { it.expenseId == id } }) {
                    problem = "The selected balances changed. Review the original bills before recording this payment."
                    return@launch
                }
                val recorded =
                    settlements.applySettlement(
                        NewSettlement(
                            groupId = gid,
                            fromUserId = if (fromPeer) peerId else me,
                            toUserId = if (fromPeer) me else peerId,
                            paymentCurrency = currency,
                            paymentAmountSubunits = amount,
                            createdBy = me,
                            // Scope to exactly what the user ticked, so paying the Uber clears the Uber (not the
                            // oldest outstanding expense to this peer).
                            expenseIds = expenseIds.map { ExpenseId(it) },
                            paymentApp = app?.name,
                            deepLinkAttempted = app != null,
                            deepLinkSucceeded = if (app != null) linkConfirmed else null,
                        ),
                    )
                // The screenshot uploads only once the payment it belongs to exists.
                if (recorded is AppResult.Ok) {
                    stagedProof.consume()?.let { proofs.attach(recorded.value.chainId, it) }
                    onSettled()
                } else {
                    problem = "The payment was not recorded. Check what is still owed on the selected bills."
                }
            } finally {
                saving = false
            }
        }
    }

    fun nameOf(id: UserId?): String =
        when (id) {
            null -> "Someone"
            userId -> "You"
            else -> members.firstOrNull { it.userId == id }?.displayName ?: "Someone"
        }
    // Every live payment between you and this person, either direction. Here a payment is its whole
    // total, so editing it re-spreads across the bills it covered (one-time-splits mockup 9).
    val pairPayments =
        allPayments
            .filter { (it.fromUserId == userId && it.toUserId == peerId) || (it.fromUserId == peerId && it.toUserId == userId) }
            .map { s ->
                proofs.decorate(
                    paymentUi(s, userId, s.paymentAmountSubunits, coveredTitles[s.id]?.size ?: 1) {
                        nameOf(it)
                    }.copy(currency = s.paymentCurrency),
                )
            }

    SettlePersonScreen(
        peerName = peerName,
        currencyCode = currency,
        shares = shares,
        theirShares = theirShares,
        startReceived = received,
        handles = handles,
        preferredApp = peer?.preferredPaymentApp,
        onBack = onBack,
        onOpenApp = { amount, app, handle, _ ->
            // Fire the deep link best-effort; the clipboard fallback lives on the confirm sheet's "Copy".
            buildDeepLink(app, handle, amount, group?.name ?: "Evenly", "balance").url?.let { urlOpener.open(it) }
        },
        onConfirmPaid = { amount, app, expenseIds -> record(amount, app, linkConfirmed = true, expenseIds) },
        onMarkPaid = { amount, expenseIds -> record(amount, app = null, linkConfirmed = false, expenseIds) },
        onRecordReceived = { amount, expenseIds -> record(amount, app = null, linkConfirmed = false, expenseIds, fromPeer = true) },
        payments = pairPayments,
        saving = saving,
        saveProblem = problem,
        previewPayment = { id, amount ->
            val paymentCurrency = allPayments.firstOrNull { it.id.value == id }?.paymentCurrency ?: currency
            paymentPreview(settlements, id, amount, paymentCurrency, scopeExpenseId = null)
        },
        onSavePayment = { id, amount -> savePaymentEdit(settlements, id, amount, userId, scopeExpenseId = null) },
        onRemovePayment = { id -> scope.launch { settlements.voidSettlement(SettlementId(id), userId) } },
        proofModel = stagedProof.model,
        onPickProof = { scope.launch { proofs.pick()?.let { stagedProof.replace(it, proofs) } } },
        onRemoveStagedProof = { stagedProof.replace(null, proofs) },
        onAddProof = { p -> scope.launch { proofs.pickAndAttach(p.chainId) } },
        onRemoveProof = { p -> p.proofId?.let { id -> scope.launch { proofs.remove(id) } } },
    )
}
