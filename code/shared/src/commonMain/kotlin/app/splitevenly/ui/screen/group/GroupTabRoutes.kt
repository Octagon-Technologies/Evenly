package app.splitevenly.ui.screen.group

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.localToday
import app.splitevenly.core.time.shortDate
import app.splitevenly.data.claim.ClaimStatus
import app.splitevenly.data.claim.IdentityPromptSnooze
import app.splitevenly.data.claim.PlaceholderClaimCoordinator
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.balance.Debt
import app.splitevenly.domain.balance.OutstandingItem
import app.splitevenly.domain.balance.Overpayment
import app.splitevenly.domain.balance.outstandingDebts
import app.splitevenly.domain.expense.ConflictSide
import app.splitevenly.domain.group.InviteLink
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.group.someoneElseJoined
import app.splitevenly.domain.repository.BillRepository
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.domain.settlement.SettlementRecord
import app.splitevenly.platform.PlatformShare
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.navigation.paymentPreview
import app.splitevenly.ui.navigation.paymentUi
import app.splitevenly.ui.navigation.rememberKnownPeople
import app.splitevenly.ui.navigation.rememberPaymentProofs
import app.splitevenly.ui.navigation.savePaymentEdit
import app.splitevenly.ui.navigation.takeShareTip
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Maps the current user's [Debt]s to display rows (one per counterparty, direction and currency; a
 * person you owe who also owes you gets a row in each section, never a net, D-02),
 * attaching the per-expense breakdown ([items], filtered to the row's direction + currency). Only the
 * user's own balances are shown — what they owe or are owed — not the full who-owes-whom log. Each
 * breakdown line is in its own expense's currency, matched to the (per-currency) debt it belongs to.
 */
fun buildBalances(
    debts: List<Debt>,
    items: List<OutstandingItem>,
    members: List<Member>,
    currentUserId: UserId?,
    today: String,
): List<DebtUi> {
    val me = currentUserId ?: return emptyList()
    val nameByUser = members.associate { it.userId.value to (it.displayName ?: "Someone") }

    fun name(id: UserId): String = nameByUser[id.value] ?: "Someone"
    return debts.filter { it.debtorUserId == me || it.creditorUserId == me }.map { d ->
        val owedToYou = d.creditorUserId == me
        val peer = if (owedToYou) d.debtorUserId else d.creditorUserId
        val lines =
            items
                .filter {
                    it.currency == d.currency &&
                        it.debtorUserId == (if (owedToYou) peer else me) &&
                        it.creditorUserId == (if (owedToYou) me else peer)
                }.map {
                    BalanceLineUi(
                        it.expenseId.value,
                        it.title,
                        dayLabel(it.expenseDate, today),
                        moneySubunits(it.remainingSubunits, it.currency),
                    )
                }
        DebtUi(
            peerUserId = peer.value,
            peerName = name(peer),
            amountText = moneySubunits(d.amountSubunits, d.currency),
            owedToYou = owedToYou,
            lines = lines,
            currency = d.currency,
        )
    }
}

/**
 * Maps the viewer's over-paid pairs (P1 #9) to banner UI. For each pair the viewer is in, it attaches the
 * payments between the two of them (from the group's settlements) so the "Review payments" expansion can
 * offer to void the duplicate. [youOverpaid] is true when the viewer is the over-paying debtor.
 */
fun buildOverpayments(
    overpayments: List<Overpayment>,
    settlements: List<SettlementRecord>,
    members: List<Member>,
    currentUserId: UserId?,
    coveredTitles: Map<SettlementId, List<String>> = emptyMap(),
): List<OverpaymentUi> {
    val me = currentUserId ?: return emptyList()
    val nameByUser = members.associate { it.userId.value to (it.displayName ?: "Someone") }

    fun name(id: UserId): String = nameByUser[id.value] ?: "Someone"
    return overpayments.mapNotNull { o ->
        if (o.debtorUserId != me && o.creditorUserId != me) return@mapNotNull null
        val youOverpaid = o.debtorUserId == me
        val peer = if (youOverpaid) o.creditorUserId else o.debtorUserId
        val payments =
            settlements
                .filter {
                    it.paymentCurrency == o.currency &&
                        ((it.fromUserId == me && it.toUserId == peer) || (it.fromUserId == peer && it.toUserId == me))
                }.map { s ->
                    val fromMe = s.fromUserId == me
                    // "Who entered this" is what tells two duplicate payments apart, so lead the caption with
                    // it, then when, then which app was used.
                    val loggedBy =
                        when {
                            s.createdBy == null -> null
                            s.createdBy == me -> "you"
                            else -> name(s.createdBy)
                        }
                    val app =
                        s.paymentApp
                            ?.lowercase()
                            ?.replaceFirstChar { it.uppercase() }
                            ?.takeIf { it.isNotBlank() }
                    val sub =
                        listOfNotNull(
                            loggedBy?.let { "Added by $it" },
                            shortDate(s.settledAt),
                            app,
                        ).joinToString(" · ")
                    // What the payment paid toward, so the user can see whether the two look like the same debt.
                    val titles = coveredTitles[s.id].orEmpty()
                    val covers =
                        when {
                            titles.isEmpty() -> ""
                            titles.size <= 3 -> "For ${titles.joinToString(", ")}"
                            else -> "For ${titles.take(2).joinToString(", ")} +${titles.size - 2} more"
                        }
                    PaymentReviewUi(
                        settlementId = s.id.value,
                        label = if (fromMe) "You paid ${name(peer)}" else "${name(peer)} paid you",
                        sub = sub,
                        amountText = moneySubunits(s.paymentAmountSubunits, s.paymentCurrency),
                        covers = covers,
                    )
                }
        OverpaymentUi(
            peerUserId = peer.value,
            peerName = name(peer),
            overpaidText = moneySubunits(o.overpaidSubunits, o.currency),
            youOverpaid = youOverpaid,
            payments = payments,
        )
    }
}

/** Human label for a stored `split_mode` token, for the edit-conflict diff. */
private fun humanizeSplitMode(mode: String): String =
    when (mode.uppercase()) {
        "EVEN" -> "Even"
        "EXACT" -> "Exact"
        "PERCENT" -> "Percent"
        "SHARE" -> "Shares"
        "ITEMIZED" -> "Itemized"
        else -> mode.lowercase().replaceFirstChar { it.uppercase() }
    }

/** Expenses tab content, wired. */
@OptIn(ExperimentalTime::class)
@Composable
fun GroupExpensesRoute(
    groupId: String,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onAdd: () -> Unit,
    onOpenExpense: (String) -> Unit,
    onOpenBill: (String) -> Unit,
    onSearch: () -> Unit,
    onClaimNames: () -> Unit = {},
    onEditExpense: (ExpenseItemUi) -> Unit = {},
) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val people = koinInject<PeopleRepository>()
    val bills = koinInject<BillRepository>()
    val auth = koinInject<AuthSession>()
    var showFilter by remember { mutableStateOf(false) }
    val gid = remember(groupId) { GroupId(groupId) }
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val expenseList by remember(gid) { expenses.observeExpenses(gid) }.collectAsStateWithLifecycle(emptyList())
    val withShares by remember(gid) { expenses.observeExpensesWithShares(gid) }.collectAsStateWithLifecycle(emptyList())
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val store = koinInject<GroupFilterStore>()
    val filter by remember(groupId) { store.filterFor(groupId) }.collectAsStateWithLifecycle()
    val today = remember { Clock.System.localToday() }
    val filtered = applyFilter(expenseList, filter, today)
    val sharesById = remember(withShares) { withShares.associate { it.expense.id.value to it.shares } }
    val hydration = koinInject<HydrationTracker>()
    val readiness by remember(userId, groupId) {
        userId?.let { hydration.observeGroupReadiness(it.value, groupId) } ?: flowOf(ListReadiness.Ready)
    }.collectAsStateWithLifecycle(ListReadiness.Waiting)
    val ui = buildGroupExpenses(group, filtered, members, userId, today, sharesById, readiness)
    val unresolved by remember(gid, userId) { bills.observeUnresolvedBills(gid, userId) }.collectAsStateWithLifecycle(emptyList())
    // Priority surface only: a bill makes the list when lines are still unclaimed AND you haven't picked
    // anything yet, so you might be one of the missing people. Bills you've already picked on, or where
    // every line has an owner, are reachable from the bill itself and would just be noise here.
    val unresolvedUi =
        unresolved
            .filter { it.unclaimedCount > 0 && it.youNeedToClaim && !it.youHavePicked }
            .map { u ->
                val sub =
                    if (u.unclaimedCount ==
                        1
                    ) {
                        "1 item has no one yet. Is it yours?"
                    } else {
                        "${u.unclaimedCount} items have no one yet. Any yours?"
                    }
                val progress = "${u.resolvedCount} of ${u.itemCount} ${if (u.itemCount == 1) "item" else "items"} picked"
                UnresolvedBillUi(u.expenseId.value, u.title, sub, progress)
            }
    // Invite link (same source/format as Group settings): the token resolves once the group has synced.
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val share = koinInject<PlatformShare>()
    val inviteToken = group?.inviteToken
    val inviteLink = inviteToken?.let { InviteLink.url(it) } ?: "Generating link…"
    // True from the tap until the share sheet is on screen: the row shows progress and ignores repeat taps.
    var sharingInvite by remember { mutableStateOf(false) }
    // The invite card waits for the roster (it always holds me once loaded), so a group with friends in it
    // never flashes the card while members load.
    val showInviteCard = userId != null && members.isNotEmpty() && !members.someoneElseJoined(userId)
    val storage = koinInject<SecureStorage>()
    var showShareTip by remember(groupId) { mutableStateOf(false) }
    LaunchedEffect(groupId) { showShareTip = storage.takeShareTip(groupId) }

    // ── "Is this you?" ───────────────────────────────────────────────────────────────────────────
    val claims = koinInject<PlaceholderClaimCoordinator>()
    val snooze = koinInject<IdentityPromptSnooze>()
    val claimStatus by claims.status.collectAsStateWithLifecycle()
    // A claim the process died in the middle of last session is finished here, silently: the server
    // already retired the name, so nothing else will ever offer it again (R2). Detached, because this
    // composable's scope is not something a money merge should depend on.
    LaunchedEffect(Unit) { claims.resumeDetached() }
    val finished by snooze.finished.collectAsStateWithLifecycle()
    val unclaimed by remember(gid, userId) {
        userId?.let { groups.observeUnclaimedNames(gid, it) } ?: flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    // A claim in flight is not a question any more: hide the names being claimed so the card can't
    // offer them again while their 5 seconds run down.
    val pendingIds =
        (claimStatus as? ClaimStatus.Undoable)
            ?.targets
            ?.map { it.placeholderUserId.value }
            ?.toSet()
            .orEmpty()
    val myName = members.firstOrNull { it.userId == userId }?.displayName.orEmpty()
    val identityNames =
        remember(unclaimed, pendingIds, myName, group?.baseCurrency) {
            unclaimed
                .filter { it.userId.value !in pendingIds }
                // Matching only ever changes ORDERING, never whether we ask: the motivating case is someone
                // added as "Chelimo" who signed up as "Andrew", which matches nothing and is exactly the
                // case that must not be missed.
                .sortedByDescending { plausiblyMe(it.displayName, myName) }
                .map { it.toUi() }
        }
    var pendingAnswer by remember { mutableStateOf<IdentityAnswer?>(null) }
    val undoText =
        (claimStatus as? ClaimStatus.Undoable)
            ?.takeIf { it.groupId.value == groupId }
            ?.let { if (it.targets.size == 1) "${it.name} is now you" else "${it.name} are now you" }
    // Losing the race or failing to reach the guard both mean nothing was written, so both say so and
    // leave the card in place. Silence here would read as "it worked" and the money wouldn't have moved.
    val claimNotice =
        when (val s = claimStatus) {
            is ClaimStatus.Lost -> {
                s.winnerName
                    ?.let { "Someone else already claimed this name. ${s.name} now belongs to $it." }
                    ?: "Someone else already claimed this name."
            }

            is ClaimStatus.Failed -> {
                "Couldn't confirm that claim. Check your connection and try again."
            }

            else -> {
                null
            }
        }?.takeIf {
            (claimStatus as? ClaimStatus.Lost)?.groupId?.value == groupId ||
                (claimStatus as? ClaimStatus.Failed)?.groupId?.value == groupId
        }

    // Leaving the tab commits a pending claim rather than leaving it hanging: the user has moved on,
    // and a claim that is never written is a claim that silently didn't happen.
    DisposableEffect(claims) {
        onDispose { claims.flushDetached() }
    }
    // A successful claim needs no toast of its own (the undo toast already said what happened), but it
    // counts as answering, so the closing note can appear once it was the last open name.
    LaunchedEffect(claimStatus) {
        if (claimStatus is ClaimStatus.Claimed) {
            snooze.markFinished(gid)
            claims.acknowledge()
        }
    }

    GroupExpensesTab(
        groupEmoji = ui.groupEmoji,
        groupName = ui.groupName,
        state = ui.state,
        onRetry = { userId?.let { me -> scope.launch { hydration.retry(me.value) } } },
        days = ui.days,
        drafts = 0,
        filterActive = filter.isActive,
        inviteLink = inviteLink,
        onBack = onBack,
        onOpenSettings = onOpenSettings,
        onAdd = onAdd,
        onOpenExpense = onOpenExpense,
        onEditExpense = onEditExpense,
        onDeleteExpense = { id -> scope.launch { expenses.deleteExpense(ExpenseId(id)) } },
        onSearch = onSearch,
        onFilter = {
            showFilter =
                true
        },
        onClearFilter = { store.clear(groupId) },
        onCopyInvite = { inviteToken?.let { clipboard.setText(AnnotatedString(InviteLink.url(it))) } },
        onShareInvite = {
            if (!sharingInvite) {
                sharingInvite = true
                scope.launch {
                    // The token lands with the group's first sync; wait for it instead of dropping the tap.
                    val token = snapshotFlow { group?.inviteToken }.filterNotNull().first()
                    // The first iOS share sheet of a launch loads every share extension on the main thread
                    // (about a second). Two frames first, so "Opening share options…" is on screen for it.
                    repeat(2) { withFrameNanos { } }
                    share.shareText(InviteLink.shareMessage(group?.name, token), "Join ${group?.name ?: "our group"} on Evenly") {
                        sharingInvite = false
                    }
                }
            }
        },
        sharingInvite = sharingInvite,
        members = members.toMemberRows(userId),
        onAddMember = { name -> groups.addMemberByName(gid, name, userId) },
        knownPeople = rememberKnownPeople(gid.value),
        onAddKnown = { k -> groups.addKnownPerson(gid, k, userId, people) },
        unresolvedBills = unresolvedUi,
        onOpenBill = onOpenBill,
        identityNames = identityNames,
        // The closing note is the receipt for the tap that emptied the list, so it needs both: this
        // person answered something here, and there is nothing left to ask.
        identityFinished = groupId in finished && identityNames.isEmpty(),
        onIdentityConfirm = { selected, shown ->
            // Never merge straight off the card: the confirm sheet has to show the money first.
            scope.launch { pendingAnswer = groups.identityAnswer(gid, selected, shown) }
        },
        onIdentityNoneOfThese = { shown -> pendingAnswer = IdentityAnswer(emptyList(), shown.map { it.id }) },
        onIdentitySeeAll = onClaimNames,
        undoToastText = undoText,
        onUndoClaim = { scope.launch { claims.undo() } },
        claimNoticeText = claimNotice,
        onDismissClaimNotice = { claims.acknowledge() },
        showInviteCard = showInviteCard,
        showShareTip = showShareTip,
        onDismissShareTip = { showShareTip = false },
        topBanner = {
            app.splitevenly.ui.navigation
                .SplitBackBanner(groupId, onDone = onBack)
        },
    )

    pendingAnswer?.let { answer ->
        IdentityClaimConfirmSheet(
            people = answer.claim,
            othersCount = if (answer.claim.isEmpty()) 0 else answer.notMe.size,
            noneConfirmLabel = "None of these are me",
            noneSub = "We won't ask about these names again. You can still claim one from group settings.",
            onConfirm = {
                pendingAnswer = null
                // Only this explicit tap writes anything. Closing the sheet writes nothing, because
                // "opened and left" also means "I'm not sure" and "I mis-tapped back".
                userId?.let { me ->
                    scope.launch {
                        claims.submit(gid, answer, me)
                        snooze.markFinished(gid)
                    }
                }
            },
            onCancel = { pendingAnswer = null },
        )
    }

    // Shown as an overlay on top of the tab, not a separate route push — matches the sheet pattern
    // used elsewhere (e.g. HomeScreen's "Create or join a group" sheet).
    if (showFilter) {
        FilterRoute(groupId = groupId, onDismiss = { showFilter = false })
    }
}

/**
 * Does this name look like it could be the viewer? Used ONLY to order the list so a likely match is
 * first. It never decides whether a name is offered, because the case worth catching is the one that
 * matches nothing at all.
 */
private fun plausiblyMe(
    candidate: String,
    myName: String,
): Boolean {
    if (myName.isBlank()) return false
    val a = candidate.trim().lowercase()
    val b = myName.trim().lowercase()
    if (a == b) return true
    val myParts = b.split(' ').filter { it.length > 2 }
    return myParts.any { a.contains(it) } || (a.length > 2 && b.contains(a))
}

/** Balances tab content, wired: the current user's pairwise debts in each payable currency,
 *  split into owe / owed sections with a per-expense breakdown behind each row (F2). */
@OptIn(ExperimentalTime::class)
@Composable
fun GroupBalancesRoute(
    groupId: String,
    onBack: () -> Unit,
    onSettleNav: (String, String) -> Unit,
    onRecordReceivedNav: (String, String) -> Unit = onSettleNav,
) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val settlements = koinInject<SettlementRepository>()
    val auth = koinInject<AuthSession>()
    val gid = remember(groupId) { GroupId(groupId) }
    val items by remember(gid) { expenses.observeOutstandingItems(gid) }.collectAsStateWithLifecycle(emptyList())
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    // Double-payment detection (P1 #9): pairs whose derived remaining went negative, + the payments behind
    // them (from the group's settlements) so a duplicate can be voided from the banner.
    val overpaymentsRaw by remember(gid, userId) { expenses.observeOverpayments(gid, userId) }.collectAsStateWithLifecycle(emptyList())
    val settlementList by remember(gid) { settlements.observeSettlements(gid) }.collectAsStateWithLifecycle(emptyList())
    val coveredTitles by remember(gid) { settlements.observeCoveredExpenseTitles(gid) }.collectAsStateWithLifecycle(emptyMap())
    val today = remember { Clock.System.localToday() }
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val proofs = rememberPaymentProofs(gid, userId)
    val rows = buildBalances(outstandingDebts(items), items, members, userId, today)
    val overpaymentsUi = buildOverpayments(overpaymentsRaw, settlementList, members, userId, coveredTitles)
    val scope = rememberCoroutineScope()

    fun nameOf(id: UserId?): String =
        when (id) {
            null -> "Someone"
            userId -> "You"
            else -> members.firstOrNull { it.userId == id }?.displayName ?: "Someone"
        }
    // Every live payment the viewer is in, newest first (the repository's order). A payment is shown at its
    // whole total, so editing it re-spreads across the bills it covered, same as the settle screen.
    val payments =
        settlementList
            .filter { it.fromUserId == userId || it.toUserId == userId }
            .map { s ->
                proofs.decorate(
                    paymentUi(s, userId, s.paymentAmountSubunits, coveredTitles[s.id]?.size ?: 1) { nameOf(it) }
                        .copy(currency = s.paymentCurrency),
                )
            }
    GroupBalancesTab(
        debts = rows,
        overpayments = overpaymentsUi,
        onBack = onBack,
        onSettle = { onSettleNav(it.peerUserId, it.currency) },
        onRecordReceived = { onRecordReceivedNav(it.peerUserId, it.currency) },
        onVoidPayment = { id -> scope.launch { settlements.voidSettlement(SettlementId(id), userId) } },
        payments = payments,
        currencyCode = group?.baseCurrency ?: "USD",
        previewPayment = { id, amount ->
            val currency = settlementList.firstOrNull { it.id.value == id }?.paymentCurrency ?: group?.baseCurrency ?: "USD"
            paymentPreview(settlements, id, amount, currency, scopeExpenseId = null)
        },
        onSavePayment = { id, amount -> savePaymentEdit(settlements, id, amount, userId, scopeExpenseId = null) },
        onAddProof = { p -> scope.launch { proofs.pickAndAttach(p.chainId) } },
        onRemoveProof = { p -> p.proofId?.let { id -> scope.launch { proofs.remove(id) } } },
    )
}

/** Conflicts tab content, wired: streams parked edit collisions; each card keeps one side. */
@Composable
fun GroupConflictsRoute(
    groupId: String,
    onBack: () -> Unit,
) {
    val groups = koinInject<GroupRepository>()
    val expenses = koinInject<ExpenseRepository>()
    val auth = koinInject<AuthSession>()
    val gid = remember(groupId) { GroupId(groupId) }
    val editConflicts by remember(gid) { expenses.observeEditConflicts(gid) }.collectAsStateWithLifecycle(emptyList())
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val nameByUser = members.associate { it.userId.value to (it.displayName ?: "Someone") }

    fun nameOf(id: UserId): String = if (id == userId) "You" else nameByUser[id.value] ?: "Someone"

    val editUis =
        editConflicts.map { ec ->
            val cur = ec.current
            val rej = ec.rejected
            val currency = ec.currency
            val loserName = nameOf(ec.rejectedBy)
            val winnerName = ec.winnerBy?.let { nameOf(it) }
            // Name the OTHER party involved (the one who isn't you): if you lost, that's the winner; if you
            // won, that's the loser. Fixes the misleading "You edited this while you did too" that came from
            // labelling the card by rejected_by (always the local pusher) with no record of who actually won.
            val otherName =
                when {
                    ec.winnerBy == userId -> loserName
                    ec.rejectedBy == userId -> winnerName ?: "Someone"
                    else -> winnerName ?: loserName
                }

            fun possessive(name: String) = if (name == "You") "yours" else "$name's"

            fun payerLabel(side: ConflictSide) = side.payerUserId?.let { nameOf(it) } ?: "—"

            // Only surface fields that actually differ between the two versions — that's the decision surface.
            val rows =
                buildList {
                    if (cur.amountSubunits != rej.amountSubunits) {
                        add(
                            ConflictRowUi(
                                "Total",
                                moneySubunits(cur.amountSubunits, currency),
                                moneySubunits(rej.amountSubunits, currency),
                            ),
                        )
                    }
                    if (cur.splitMode != rej.splitMode) {
                        add(ConflictRowUi("Split", humanizeSplitMode(cur.splitMode), humanizeSplitMode(rej.splitMode)))
                    }
                    if (cur.payerUserId != rej.payerUserId) {
                        add(ConflictRowUi("Paid by", payerLabel(cur), payerLabel(rej)))
                    }
                    if (cur.title != rej.title) {
                        add(ConflictRowUi("Title", cur.title, rej.title))
                    }
                    // Other participants whose owed amount changed (the viewing user is in the highlighted row).
                    (cur.shares.keys + rej.shares.keys).filter { it != userId }.distinct().forEach { uid ->
                        val a = cur.shares[uid]
                        val b = rej.shares[uid]
                        if (a != b) {
                            add(
                                ConflictRowUi(
                                    nameOf(uid),
                                    a?.let { moneySubunits(it, currency) } ?: "—",
                                    b?.let { moneySubunits(it, currency) } ?: "—",
                                ),
                            )
                        }
                    }
                }
            val yourCurrent = userId?.let { cur.shares[it] }
            val yourRejected = userId?.let { rej.shares[it] }
            val yourShare =
                if (yourCurrent != null || yourRejected != null) {
                    ConflictCompareUi(
                        currentText = yourCurrent?.let { moneySubunits(it, currency) } ?: "—",
                        rejectedText = yourRejected?.let { moneySubunits(it, currency) } ?: "—",
                        changed = yourCurrent != yourRejected,
                    )
                } else {
                    null
                }

            EditConflictUi(
                conflictId = ec.id,
                headline = "$otherName edited this while you did too",
                expenseTitle = cur.title,
                subhead =
                    when {
                        winnerName == null -> "This version stays unless you switch"
                        winnerName == "You" -> "Your version is currently saved"
                        else -> "$winnerName's version is currently saved"
                    },
                currentColLabel = winnerName ?: "Saved",
                rejectedColLabel = loserName,
                yourShare = yourShare,
                rows = rows,
                keepLabel = if (winnerName == null) "Keep current" else "Keep ${possessive(winnerName)}",
                useLabel = "Use ${possessive(loserName)}",
            )
        }
    GroupConflictsTab(
        editConflicts = editUis,
        onBack = onBack,
        onKeepCurrent = { ui -> scope.launch { expenses.resolveEditConflict(ui.conflictId, useRejected = false, resolvedBy = userId) } },
        onUseRejected = { ui -> scope.launch { expenses.resolveEditConflict(ui.conflictId, useRejected = true, resolvedBy = userId) } },
    )
}
