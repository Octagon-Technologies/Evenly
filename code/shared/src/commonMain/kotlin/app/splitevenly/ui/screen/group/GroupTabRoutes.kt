package app.splitevenly.ui.screen.group

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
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
import app.splitevenly.domain.balance.Overpayment
import app.splitevenly.domain.expense.ConflictSide
import app.splitevenly.domain.group.InviteLink
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.group.someoneElseJoined
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.key
import app.splitevenly.domain.repository.BillRepository
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.domain.settlement.SettlementRecord
import app.splitevenly.platform.PlatformShare
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.navigation.GroupPeopleRoute
import app.splitevenly.ui.navigation.PersonPaymentSheet
import app.splitevenly.ui.navigation.paymentPreview
import app.splitevenly.ui.navigation.paymentUi
import app.splitevenly.ui.navigation.rememberInviteCheck
import app.splitevenly.ui.navigation.rememberKnownPeople
import app.splitevenly.ui.navigation.rememberPaymentProofs
import app.splitevenly.ui.navigation.rememberPeople
import app.splitevenly.ui.navigation.savePaymentEdit
import app.splitevenly.ui.navigation.takeShareTip
import app.splitevenly.ui.navigation.toNetLine
import app.splitevenly.ui.screen.expense.paymentMethodLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Possible double payments between the viewer and someone in this group, until the viewer approves them
 * ([approved] holds the keys of those they did). Any other extra money asks nothing, so it has no card here.
 */
fun buildDoublePayments(
    overpayments: List<Overpayment>,
    settlements: List<SettlementRecord>,
    members: List<Member>,
    currentUserId: UserId?,
    approved: Set<String> = emptySet(),
): List<DoublePaymentUi> {
    val me = currentUserId ?: return emptyList()
    val nameByUser = members.associate { it.userId.value to capitalizeName(it.displayName ?: "Someone") }

    fun name(id: UserId): String = nameByUser[id.value] ?: "Someone"
    return overpayments.filter { it.repeatedPayment && (it.debtorUserId == me || it.creditorUserId == me) }.mapNotNull { o ->
        val youPaid = o.debtorUserId == me
        val peer = if (youPaid) o.creditorUserId else o.debtorUserId

        fun money(subunits: Long) = moneySubunits(subunits, o.currency)
        // Once later bills have used some of it, a lowered share no longer says what is still extra.
        val fromPayments = o.overpaidSubunits - (o.loweredSubunits.takeIf { it <= o.overpaidSubunits } ?: 0L)
        val lastTwo =
            settlements
                .filter { it.fromUserId == o.debtorUserId && it.toUserId == o.creditorUserId && it.paymentCurrency == o.currency }
                .sortedByDescending { it.settledAt }
                .take(2)
                .map { s ->
                    val by =
                        when (s.createdBy) {
                            null -> ""
                            me -> ", added by you"
                            else -> ", added by ${name(s.createdBy)}"
                        }
                    PaymentReviewUi(
                        settlementId = s.id.value,
                        label = shortDate(s.settledAt) + by,
                        sub = paymentMethodLabel(s.paymentApp).orEmpty(),
                        amountText = money(s.paymentAmountSubunits),
                    )
                }
        DoublePaymentUi(peer.value, name(peer), youPaid, money(fromPayments), lastTwo)
            .takeIf { fromPayments > 0L && lastTwo.size == 2 && it.key !in approved }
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

private const val PAID_BACK_TOAST_MS = 2_500L

/** What "Pay back" was tapped on. Taken once, so a sync behind the sheet can't change what is being paid. */
private class PayBack(
    val person: Person,
    val currency: String,
) {
    val everything = NetPayment((person.youOweExpenses + person.expenses).filter { it.currency == currency }.map { it.toNetLine() })

    /** Only the extra, so the payment goes to no expense and leaves what is owed on those alone. */
    val extra = NetPayment(everything.lines.filter { it.isExtra && it.youOwe })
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
    joinedText: String? = null,
    joiningIds: Set<String> = emptySet(),
) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val people = koinInject<PeopleRepository>()
    val bills = koinInject<BillRepository>()
    val auth = koinInject<AuthSession>()
    var showFilter by remember { mutableStateOf(false) }
    val gid = remember(groupId) { GroupId(groupId) }
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val expenseList by remember(gid) { expenses.observeExpenses(gid) }.collectAsStateWithLifecycle(null)
    val withShares by remember(gid) { expenses.observeExpensesWithShares(gid) }.collectAsStateWithLifecycle(emptyList())
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val store = koinInject<GroupFilterStore>()
    val filter by remember(groupId) { store.filterFor(groupId) }.collectAsStateWithLifecycle()
    val today = remember { Clock.System.localToday() }
    val filtered = applyFilter(expenseList.orEmpty(), filter, today)
    val sharesById = remember(withShares) { withShares.associate { it.expense.id.value to it.shares } }
    val hydration = koinInject<HydrationTracker>()
    val readiness by remember(userId, groupId) {
        userId?.let { hydration.observeGroupReadiness(it.value, groupId) } ?: flowOf(ListReadiness.Waiting)
    }.collectAsStateWithLifecycle(ListReadiness.Waiting)
    // Ready can beat the first Room emission after a join. An initial null is still loading.
    val feedReadiness = if (expenseList == null) ListReadiness.Waiting else readiness
    val ui = buildGroupExpenses(group, filtered, members, userId, today, sharesById, feedReadiness)
    // The same read the Balances tab is drawn from, so the two can't disagree about who is owed what.
    val balances = rememberPeople(remember(groupId) { PeopleScope.Group(groupId) })
    val overpaid = remember(balances) { buildOverpaid(balances?.everyone.orEmpty()) }
    var payingBack by remember(groupId) { mutableStateOf<PayBack?>(null) }
    var paidBackText by remember(groupId) { mutableStateOf<String?>(null) }
    LaunchedEffect(paidBackText) {
        if (paidBackText != null) {
            delay(PAID_BACK_TOAST_MS)
            paidBackText = null
        }
    }
    val unresolved by remember(gid, userId) { bills.observeUnresolvedBills(gid, userId) }.collectAsStateWithLifecycle(emptyList())
    // Priority surface only: a bill makes the list when lines are still unclaimed AND you haven't picked
    // anything yet, so you might be one of the missing people. Bills you've already picked on, or where
    // every line has an owner, are reachable from the bill itself and would just be noise here.
    val unresolvedUi =
        unresolved
            .filter { it.itemCount - it.resolvedCount > it.unclaimedCount || (it.unclaimedCount > 0 && it.youNeedToClaim && !it.youHavePicked) }
            .map { u ->
                val needsFix = u.itemCount - u.resolvedCount > u.unclaimedCount
                val sub =
                    if (needsFix) "Needs fixing" else if (u.unclaimedCount ==
                        1
                    ) {
                        "1 item has no one yet. Is it yours?"
                    } else {
                        "${u.unclaimedCount} items have no one yet. Any yours?"
                    }
                val progress = "${u.resolvedCount} of ${u.itemCount} ${if (u.itemCount == 1) "item" else "items"} picked"
                UnresolvedBillUi(u.expenseId.value, u.title, sub, progress, needsFix)
            }
    // Invite link (same source/format as Group settings): the token resolves once the group has synced.
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val share = koinInject<PlatformShare>()
    val checkInvite = rememberInviteCheck()
    var verified by remember(gid, group?.inviteToken, userId) { mutableStateOf<String?>(null) }
    LaunchedEffect(gid, group?.inviteToken, userId) {
        if (userId != null && group != null) verified = checkInvite(gid, false)
    }
    val inviteLink = verified?.let { InviteLink.url(it) } ?: "Tap Share to check the link"
    // True from the tap until the share sheet is on screen: the row shows progress and ignores repeat taps.
    var sharingInvite by remember { mutableStateOf(false) }
    // The invite card waits for the roster (it always holds me once loaded), so a group with friends in it
    // never flashes the card while members load.
    val rosterKnown = readiness == ListReadiness.Ready || members.size > 1
    val showInviteCard = rosterKnown && userId != null && members.isNotEmpty() && !members.someoneElseJoined(userId)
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
    val undoable = (claimStatus as? ClaimStatus.Undoable)?.takeIf { it.groupId == gid }
    val pendingIds = joiningIds + undoable?.targets.orEmpty().map { it.placeholderUserId.value }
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
        undoable?.takeIf { joinedText == null }
            ?.let { if (it.targets.size == 1) "${capitalizeName(it.name)} is now you" else "${capitalizeName(it.name)} are now you" }
    // Losing the race or failing to reach the guard both mean nothing was written, so both say so and
    // leave the card in place. Silence here would read as "it worked" and the money wouldn't have moved.
    val claimNotice =
        when (val s = claimStatus) {
            is ClaimStatus.Lost -> {
                "${s.winnerName?.let { capitalizeName(it) } ?: "Someone"} already claimed ${capitalizeName(s.name)}"
            }

            is ClaimStatus.Failed -> {
                "Couldn't claim ${capitalizeName(s.name)}. Try again."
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
        onCopyInvite = {
            val token = checkInvite(gid, true)
            verified = token
            if (token != null) clipboard.setText(AnnotatedString(InviteLink.url(token)))
            token != null
        },
        onShareInvite = {
            if (!sharingInvite) {
                sharingInvite = true
                scope.launch {
                    val token = checkInvite(gid, true)
                    verified = token
                    if (token == null) {
                        sharingInvite = false
                        return@launch
                    }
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
        members = if (rosterKnown) members.filterNot { it.userId.value in joiningIds }.toMemberRows(userId) else emptyList(),
        onAddMember = { name -> groups.addMemberByName(gid, name, userId) },
        knownPeople = rememberKnownPeople(gid.value),
        onAddKnown = { k -> groups.addKnownPerson(gid, k, userId, people) },
        unresolvedBills = unresolvedUi,
        onOpenBill = onOpenBill,
        overpaid = overpaid,
        onPayBack = { o -> balances?.everyone?.firstOrNull { it.key == o.personKey }?.let { payingBack = PayBack(it, o.currency) } },
        paidBackText = paidBackText,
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
            if (joinedText != null) {
                JoinedNotice(
                    joinedText, if (undoable != null) ({ scope.launch { claims.undo() } }) else null,
                    Modifier.padding(horizontal = 16.dp),
                )
            }
            app.splitevenly.ui.navigation
                .SplitBackBanner(groupId, onDone = onBack)
        },
    )

    payingBack?.let { p ->
        PersonPaymentSheet(
            person = p.person,
            currency = p.currency,
            ticked = p.extra,
            all = p.everything,
            viewerPays = true,
            onDismiss = { payingBack = null },
            onSaved = { paid ->
                paidBackText = "Recorded ${moneySubunits(paid, p.currency)} to ${capitalizeName(p.person.name)}"
                payingBack = null
            },
            showsTicks = false,
        )
    }

    pendingAnswer?.let { answer ->
        IdentityClaimConfirmSheet(
            people = answer.claim,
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

/**
 * Balances tab content: the People screen fixed to this group (D3), with the group's double-payment alert
 * on top (P1 #9) so a payment recorded twice can still be removed right here.
 */
@Composable
fun GroupBalancesRoute(
    groupId: String,
    onBack: () -> Unit,
    onSeeAllGroups: () -> Unit = {},
    onOpenPerson: (personKey: String, scope: String) -> Unit = { _, _ -> },
    onOpenPayments: (scope: String) -> Unit = {},
) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val settlements = koinInject<SettlementRepository>()
    val auth = koinInject<AuthSession>()
    val gid = remember(groupId) { GroupId(groupId) }
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val overpaymentsRaw by remember(gid, userId) { expenses.observeOverpayments(gid, userId) }.collectAsStateWithLifecycle(emptyList())
    val settlementList by remember(gid) { settlements.observeSettlements(gid) }.collectAsStateWithLifecycle(emptyList())
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    val storage = koinInject<SecureStorage>()
    // Null until read, so a pair already answered for does not flash its question.
    var approved by remember(groupId) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(groupId) {
        approved =
            storage
                .getString(APPROVED_PREFIX + groupId)
                .orEmpty()
                .split(',')
                .filter { it.isNotEmpty() }
                .toSet()
    }
    val alerts = approved?.let { buildDoublePayments(overpaymentsRaw, settlementList, members, userId, it) }.orEmpty()
    GroupPeopleRoute(
        groupId = groupId,
        groupName = group?.name.orEmpty(),
        groupEmoji = group?.emoji ?: "💸",
        onBack = onBack,
        onSeeAllGroups = onSeeAllGroups,
        onOpenPerson = onOpenPerson,
        onOpenPayments = onOpenPayments,
        topContent = {
            if (alerts.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    alerts.forEach { o ->
                        DoublePaymentCard(
                            o,
                            onVoid = { id -> scope.launch { settlements.voidSettlement(SettlementId(id), userId) } },
                            onApprove = {
                                val keys = approved.orEmpty() + o.key
                                approved = keys
                                scope.launch { storage.putString(APPROVED_PREFIX + groupId, keys.joinToString(",")) }
                            },
                        )
                    }
                }
            }
        },
    )
}

/** The possible double payments someone approved, per group and on this phone only. */
private const val APPROVED_PREFIX = "both_payments_real_"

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

    val nameByUser = members.associate { it.userId.value to capitalizeName(it.displayName ?: "Someone") }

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
