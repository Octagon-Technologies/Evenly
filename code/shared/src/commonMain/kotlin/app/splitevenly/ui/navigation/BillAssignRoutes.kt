package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.expense.AssignOrder
import app.splitevenly.domain.expense.AssignSession
import app.splitevenly.domain.expense.BillView
import app.splitevenly.domain.expense.EditBill
import app.splitevenly.domain.expense.EditBillItem
import app.splitevenly.domain.expense.ServingSnapshot
import kotlinx.coroutines.delay
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.expense.progress
import app.splitevenly.domain.expense.receiptOrder
import app.splitevenly.domain.expense.resolvedItemIds
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.duplicateNameOf
import app.splitevenly.domain.repository.BillRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.screen.bill.AssignRowUi
import app.splitevenly.ui.screen.bill.AssignScreenState
import app.splitevenly.ui.screen.bill.BillAssignLoading
import app.splitevenly.ui.screen.bill.BillAssignScreen
import app.splitevenly.ui.screen.bill.ClaimItemUi
import app.splitevenly.ui.screen.bill.ClaimParticipantUi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import app.splitevenly.domain.expense.unresolvedLines
import org.koin.compose.koinInject

/**
 * This visit's accordion state, held on the ClaimBill back-stack entry so it survives a push (edit
 * bill, QR, progress) and Back, and is discarded when the person leaves the bill flow. A `remember` in
 * the wrapper would not: a push disposes the destination underneath (ui/AGENTS.md).
 */
class AssignSessionHolder : ViewModel() {
    var finishing by mutableStateOf(false)
    val pendingWrites = MutableStateFlow(0)
    var session by mutableStateOf<AssignSession?>(null)
    val writeLock = Mutex()
    var notice by mutableStateOf<String?>(null)
}

/**
 * "Assign the items", wired (docs/features/split-by-items-flow.md §3). Every bill emission, local or
 * remote, is folded through [AssignOrder.reconcile], which leaves the open card where it is.
 * [focusItemId] opens that line first (the progress screen's "Assign it").
 */
@Composable
fun BillAssignRoute(
    groupId: String,
    expenseId: String,
    focusItemId: String?,
    // A later "Assign it" aimed at this same visit (review or progress popped back to it). Consumed once.
    focusRequest: String?,
    onFocusConsumed: () -> Unit,
    onBack: () -> Unit,
    onReviewEdits: () -> Unit,
    onFinish: () -> Unit,
) {
    val bills = koinInject<BillRepository>()
    val groups = koinInject<GroupRepository>()
    val auth = koinInject<AuthSession>()
    val storage = koinInject<SecureStorage>()
    val gid = remember(groupId) { GroupId(groupId) }
    val eid = remember(expenseId) { ExpenseId(expenseId) }
    val holder = viewModel { AssignSessionHolder() }
    val bill by remember(eid) { bills.observeBill(eid) }.collectAsStateWithLifecycle(null)
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val pendingEdits by remember(eid) { bills.observePendingEdits(eid) }.collectAsStateWithLifecycle(emptyList())
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val scope = holder.viewModelScope
    var undo by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(5000)
            undo = null
        }
    }
    var changesSeenAt by remember(eid) { mutableStateOf(0L) }
    LaunchedEffect(eid, pendingEdits) {
        changesSeenAt = storage.getString(changesSeenKey(eid.value))?.toLongOrNull() ?: 0L
    }

    LaunchedEffect(bill) {
        val view = bill ?: return@LaunchedEffect
        val order = view.receiptOrder()
        val resolved = view.resolvedItemIds()
        val current = holder.session
        if (current == null) {
            // A normal visit starts collapsed. Only a link directly to an item should open it.
            holder.session = AssignOrder.start(order, resolved, focusItemId).copy(activeItemId = focusItemId?.takeIf { it in order })
            return@LaunchedEffect
        }
        val next = AssignOrder.reconcile(current, order, resolved)
        if (current.activeItemId != null && next.activeItemId == null) {
            holder.notice = "That item was removed from the bill, so it is no longer open."
        }
        holder.session = next
    }

    LaunchedEffect(focusRequest, holder.session != null, bill != null) {
        val id = focusRequest ?: return@LaunchedEffect
        val view = bill ?: return@LaunchedEffect
        val current = holder.session ?: return@LaunchedEffect
        holder.session = AssignOrder.open(current, id, view.receiptOrder(), view.resolvedItemIds())
        onFocusConsumed()
    }

    val view = bill
    val session = holder.session
    if (view == null || session == null) {
        BillAssignLoading(onBack)
        return
    }
    val me = userId
    val names = billNames(view, members.associate { it.userId.value to capitalizeName(it.displayName ?: "Someone") }, me)
    val order = view.receiptOrder()
    val layout = AssignOrder.layout(session, order)
    val overIds = view.reconcile.filter { it.status == ItemStatus.OVERCLAIMED }.map { it.itemId }.toSet()
    val completed = layout.completed.filterNot { it in overIds }
    val state =
        AssignScreenState(
            title = view.expense.title,
            currency = view.expense.currency,
            totalSubunits = view.expense.amountSubunits,
            items = view.toClaimItems(names::nameOf),
            completedIds = completed,
            unfinishedIds = order.filterNot { it in completed },
            activeItemId = layout.activeItemId,
            participants = names.participants,
            resolvedCount = view.progress().resolvedCount,
            groupPeople =
                members.map {
                    ClaimParticipantUi(it.userId.value, capitalizeName(it.displayName ?: "Someone"), me != null && it.userId == me)
                },
        )

    // Wait for queued assignments before leaving.
    fun afterWrites(action: () -> Unit) {
        scope.launch { holder.writeLock.withLock { action() } }
    }
    suspend fun saveServings(expected: ServingSnapshot, next: List<Set<String>>, who: UserId): Boolean {
        holder.notice = null
        val result = bills.setServings(eid, expected.itemId, next.map { slot -> slot.map { UserId(it) } }, who, expected)
        if (result is AppResult.Err) holder.notice = "The servings couldn't be saved. Check the latest picks and try again."
        return result is AppResult.Ok
    }
    /**
     * Adds each typed name to the group. Returns their ids by the same keys, or null after saying what failed.
     * A name that joined while the sheet was open is that person: a second add would be refused as a duplicate.
     */
    suspend fun createPeople(typed: Map<String, String>, who: UserId): Map<String, String>? =
        buildMap {
            for ((key, name) in typed) {
                val existing = groups.observeMembers(gid).first().firstOrNull { duplicateNameOf(name, listOfNotNull(it.displayName)) != null }
                if (existing != null) {
                    put(key, existing.userId.value)
                    continue
                }
                val added = groups.addPlaceholder(gid, name, createdBy = who)
                if (added !is AppResult.Ok) {
                    holder.notice = "Couldn't add $name. Try again."
                    return null
                }
                put(key, added.value.userId.value)
            }
        }
    // The roster is the bill's participants, so a group member or a new placeholder only shows up here once
    // they join the bill. A bill with no participant rows falls back to the whole group, so that roster is
    // written down first or adding one person would hide everyone else.
    suspend fun joinBill(latest: BillView, ids: Set<String>) {
        val onBill = latest.participants.map { it.userId.value }.toSet()
        val joining = ids - onBill
        if (joining.isNotEmpty() && latest.participants.isEmpty()) {
            names.participants.forEach { bills.setParticipant(eid, UserId(it.userId), included = true) }
        }
        joining.forEach { bills.setParticipant(eid, UserId(it), included = true) }
    }
    suspend fun saveQuantity(expected: ServingSnapshot, quantity: Int, who: UserId): Boolean {
        holder.notice = null
        val current = bills.observeBill(eid).first() ?: return false
        val result = bills.editBill(eid, EditBill(
            title = current.expense.realTitle,
            expenseDate = current.expense.expenseDate,
            payerUserId = current.expense.payerUserId,
            items = current.items.map {
                EditBillItem(it.id, it.label, if (it.id == expected.itemId) quantity else it.quantity, it.lineTotalSubunits)
            },
            extras = current.extras,
            editedBy = who,
            opened = current,
            expectedServings = expected,
        ))
        if (result is AppResult.Err) holder.notice = "The quantity couldn't be saved. Check the latest picks and try again."
        return result is AppResult.Ok
    }
    var finishIssues by remember { mutableStateOf<List<app.splitevenly.domain.expense.UnresolvedLine>>(emptyList()) }
    // One write at a time, in tap order: two quick taps can precede Room's first emission, so each reads the
    // bill under the lock and includes the one before it. Finish waits for the count to reach zero.
    fun write(block: suspend () -> Unit) {
        if (holder.finishing) return
        holder.pendingWrites.update { it + 1 }
        scope.launch {
            try { holder.writeLock.withLock { block() } } finally { holder.pendingWrites.update { it - 1 } }
        }
    }
    fun finish(allowRepairLater: Boolean = false) {
        if (holder.finishing) return
        holder.finishing = true
        scope.launch {
            var exited = false
            try {
                holder.pendingWrites.first { it == 0 }
                val latest = bills.observeBill(eid).first()
                val issues = latest?.unresolvedLines()?.let(::finishRepairLines).orEmpty()
                if (issues.isNotEmpty() && !allowRepairLater) {
                    finishIssues = issues
                    return@launch
                }
                if (me == null || latest == null || bills.markDone(eid, me, true) is AppResult.Err) {
                    holder.notice = "Couldn't save that you're done. Your picks are safe. Tap to try again."
                    return@launch
                }
                exited = true
                onFinish()
            } finally { if (!exited) holder.finishing = false }
        }
    }
    BillAssignScreen(
        state = state,
        onBack = { afterWrites(onBack) },
        onOpenItem = { id -> holder.session = AssignOrder.open(session, id, order, view.resolvedItemIds()) },
        onToggleMember = { itemId, uid ->
            val who = me ?: return@BillAssignScreen
            write {
                val latest = bills.observeBill(eid).first() ?: return@write
                val line = latest.toClaimItems(names::nameOf).firstOrNull { it.id == itemId && !it.opensServings } ?: return@write
                val ids = line.toggledMembers(uid).map { UserId(it) }
                // Removing the last solo assignment also has to clear its claim. Joining an existing
                // solo goes through setPortion, which owns the conversion to a shared serving.
                val result = if (ids.isEmpty()) {
                    bills.setServings(eid, itemId, listOf(emptyList()), who)
                } else {
                    bills.setPortion(eid, itemId, "${itemId}__all", ids, 1, who)
                }
                if (result is AppResult.Err) holder.notice = "Couldn't save that. Check your connection and tap again."
            }
        },
        // One atomic teardown + rebuild of the line's servings (BillRepository.setServings, #15).
        onSetServings = { item, pick ->
            val who = me ?: return@BillAssignScreen
            write {
                val before = item.servingSnapshot()
                val latest = bills.observeBill(eid).first() ?: return@write
                // Checked before anyone is added: a refused save must not leave a new name in the group.
                if (latest.toClaimItems(names::nameOf).firstOrNull { it.id == item.id }?.servingSnapshot() != before) {
                    holder.notice = "The servings couldn't be saved. Check the latest picks and try again."
                    return@write
                }
                val created = createPeople(pick.newNames, who) ?: return@write
                val servings = pick.resolved(created)
                joinBill(latest, servings.flatten().toSet())
                saveServings(before, servings, who)
            }
        },
        onTakeOff = { item, index ->
            val who = me ?: return@BillAssignScreen
            val before = item.servingSnapshot()
            val next = before.takeOff(index)
            write {
                if (saveServings(before, next, who)) {
                    undo = "Serving taken off" to {
                        saveServings(before.copy(slots = next), before.slots, who)
                    }
                }
            }
        },
        onRestoreQuantity = { item ->
            val who = me ?: return@BillAssignScreen
            val before = item.servingSnapshot()
            write {
                if (saveQuantity(before, item.assignedQty, who)) {
                    undo = "${item.label} is ${item.assignedQty} servings again." to {
                        saveQuantity(before.copy(quantity = item.assignedQty), before.quantity, who)
                    }
                }
            }
        },
        undoMessage = undo?.first,
        onUndo = {
            val action = undo?.second
            undo = null
            if (action != null) write { action() }
        },
        onPickPeople = { itemId, pick ->
            val who = me ?: return@BillAssignScreen
            write {
                val latest = bills.observeBill(eid).first() ?: return@write
                if (latest.items.none { it.id == itemId && it.quantity == 1 }) {
                    holder.notice = "This item changed. Open it again to pick people."
                    return@write
                }
                val created = createPeople(pick.newNames.associateBy { it }, who) ?: return@write
                val ids = pick.userIds + created.values
                joinBill(latest, ids)
                if (bills.setPortion(eid, itemId, "${itemId}__all", ids.map { UserId(it) }, 1, who) is AppResult.Err) {
                    holder.notice = "Couldn't save that. Check your connection and tap again."
                }
            }
        },
        onReviewEdits = { afterWrites(onReviewEdits) },
        onFinish = { finish() },
        finishing = holder.finishing,
        finishIssues = finishIssues,
        onDismissFinishIssues = { finishIssues = emptyList() },
        onSaveAndFixLater = { finishIssues = emptyList(); finish(true) },
        unseenChangeCount = pendingEdits.count { it.proposedAt > changesSeenAt },
        notice = holder.notice,
        onDismissNotice = { holder.notice = null },
    )
}

internal fun ClaimItemUi.toggledMembers(uid: String): Set<String> {
    val current = assignedMemberIds
    return if (uid in current) current - uid else current + uid
}

/** Display names for one bill: the viewer is "You", and the roster falls back to the group. */
internal class BillNames(
    val participants: List<ClaimParticipantUi>,
    private val nameByUser: Map<String, String>,
    private val me: UserId?,
) {
    fun nameOf(uid: String): String = if (me != null && uid == me.value) "You" else (nameByUser[uid] ?: "Someone")
}

internal fun billNames(
    view: BillView,
    nameByUser: Map<String, String>,
    me: UserId?,
): BillNames {
    val ids =
        view.participants
            .map { it.userId.value }
            .ifEmpty { nameByUser.keys.toList() }
            .distinct()
    val participants = ids.map { ClaimParticipantUi(it, nameByUser[it] ?: "Someone", me != null && it == me.value) }
    return BillNames(participants, nameByUser, me)
}

/** The bill's lines in receipt order as who-had-what rows, numbered as printed. */
internal fun BillView.toClaimItems(nameOf: (String) -> String): List<ClaimItemUi> {
    val claimsByItem = claims.groupBy { it.itemId }
    val portions = shares.filter { it.portionId != null }.groupBy { it.itemId to it.portionId!! }
    val statusById = reconcile.associate { it.itemId to it.status }
    val byId = items.associateBy { it.id }
    return receiptOrder().mapIndexedNotNull { index, id ->
        val item = byId[id] ?: return@mapIndexedNotNull null
        val perUnit = if (item.quantity <= 0) item.lineTotalSubunits else (item.lineTotalSubunits + item.quantity / 2) / item.quantity
        val legacy = shares.filter { it.itemId == item.id && it.portionId == null }
        val hasExplicit = portions.keys.any { it.first == item.id }
        val lineClaims = claimsByItem[item.id].orEmpty().filter { it.quantity > 0 }
        val legacySingleUnit = item.quantity == 1 && !hasExplicit && legacy.isNotEmpty() && lineClaims.sumOf { it.quantity } <= 1
        val solo =
            lineClaims.filterNot { legacySingleUnit }.map { claim ->
                AssignRowUi(null, listOf(claim.userId.value), listOf(nameOf(claim.userId.value)), claim.quantity, perUnit * claim.quantity)
            }
        val shared =
            portions.filterKeys { it.first == item.id }.map { (key, rows) ->
                AssignRowUi(
                    key.second,
                    rows.map { it.userId.value },
                    rows.map { nameOf(it.userId.value) },
                    rows.first().quantity,
                    perUnit * rows.first().quantity,
                )
            }
        ClaimItemUi(
            id = item.id,
            label = item.label,
            quantity = item.quantity,
            lineTotalSubunits = item.lineTotalSubunits,
            rows = solo + shared + if (!hasExplicit && legacy.isNotEmpty() && item.quantity > solo.sumOf { it.quantity }) {
                val remaining = item.quantity - solo.sumOf { it.quantity }
                listOf(AssignRowUi("legacy", legacy.map { it.userId.value }, legacy.map { nameOf(it.userId.value) }, remaining, perUnit * remaining))
            } else emptyList(),
            status = statusById[item.id] ?: ItemStatus.UNCLAIMED,
            number = index + 1,
        )
    }
}

internal fun finishRepairLines(lines: List<app.splitevenly.domain.expense.UnresolvedLine>) =
    lines.filter { it.status == ItemStatus.OVERCLAIMED }
