package app.splitevenly.ui.screen.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.balance.Debt
import app.splitevenly.domain.group.Group
import app.splitevenly.domain.group.NewGroup
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.domain.repository.SettlementRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * Home group-list state (06 §3.3). Reactively maps the current user's groups (local-first `Flow` off
 * Room) into [HomeUiState]; [createGroup] writes through [GroupRepository]. Each card's member count +
 * the viewer's net balance are rolled up live from the members/balances streams (F4).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val groups: GroupRepository,
    private val expenses: ExpenseRepository,
    private val settlements: SettlementRepository,
    private val auth: AuthSession,
    private val hydration: HydrationTracker,
) : ViewModel() {
    val state: StateFlow<HomeUiState> =
        auth.currentUserId
            .flatMapLatest { uid ->
                if (uid == null) {
                    flowOf(HomeUiState.Empty)
                } else {
                    combine(
                        cardsFlow(uid, archived = false),
                        cardsFlow(uid, archived = true),
                        groups.observeDeletedGroups(uid),
                        hydration.observeUserReadiness(uid.value),
                    ) { active, archived, deleted, readiness ->
                        homeState(
                            active,
                            archived,
                            deleted.size,
                            readiness,
                            now = Clock.System.nowEpochMillis(),
                            deletedOneTimeCount = deleted.count { it.isQuick },
                        )
                    }
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState.Loading)

    /** Re-runs the full sync after a failed first pull. */
    fun retry() {
        val uid = auth.currentUserId.value ?: return
        viewModelScope.launch { hydration.retry(uid.value) }
    }

    /** Live cards for the user's active (or archived) groups, each rolled up from its members + balances. */
    private fun cardsFlow(
        uid: UserId,
        archived: Boolean,
    ): Flow<List<GroupCardUi>> {
        val source = if (archived) groups.observeArchivedGroupsForUser(uid) else groups.observeGroupsForUser(uid)
        return source.flatMapLatest { list ->
            if (list.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(list.map { cardFlow(it, uid, archived) }) { it.toList() }
            }
        }
    }

    /** A live card for one group: real member count + the viewer's net (in the group base currency). */
    private fun cardFlow(
        group: Group,
        uid: UserId,
        archived: Boolean,
    ): Flow<GroupCardUi> = if (group.isQuick) quickCardFlow(group, uid) else groupCardFlow(group, uid, archived)

    /** A quick split's card: its one bill, who has paid, and the viewer's net on it. */
    private fun quickCardFlow(
        group: Group,
        uid: UserId,
    ): Flow<GroupCardUi> =
        combine(
            groups.observeMembers(group.id),
            expenses.observeBalances(group.id),
            expenses.observeExpensesWithShares(group.id),
            settlements.observeSettlements(group.id),
        ) { members, debts, bills, payments ->
            quickSplitCard(
                group = group,
                viewer = uid,
                memberNames = members.map { it.displayName?.let(::capitalizeName) },
                debts = debts,
                bill = bills.minByOrNull { it.expense.createdAt },
                lastPaymentAt = payments.maxOfOrNull { it.settledAt },
                otherNames = members.filter { it.userId != uid }.map { capitalizeName(it.displayName?.takeIf(String::isNotBlank) ?: "?") },
            )
        }

    private fun groupCardFlow(
        group: Group,
        uid: UserId,
        archived: Boolean,
    ): Flow<GroupCardUi> =
        combine(
            groups.observeMembers(group.id),
            expenses.observeBalances(group.id),
            expenses.observeExpenses(group.id),
        ) { members, debts, groupExpenses ->
            // Both directions, never one net (D-02): "you owe $50" beside "you're owed $100" is what the
            // Balances tab shows, and a net "$50 owed" here would be the same mismatch again.
            val balances = if (archived) emptyList() else homeBalances(debts, uid)
            group.toCard(
                memberCount = members.size.coerceAtLeast(1),
                balances = balances,
                hasExpenses = groupExpenses.isNotEmpty(),
            )
        }

    init {
        // The client half of the 30-day purge. Home is the right trigger: it is the one screen every
        // session passes through, it is where Recently deleted is read from, and a device that was
        // offline for the whole window catches up here on its next launch rather than waiting for a
        // server that has already purged the rows a pull would have needed to carry the news.
        viewModelScope.launch { groups.purgeExpiredDeletedGroups() }
    }

    private val _errors = Channel<String>(Channel.BUFFERED)
    val errors = _errors.receiveAsFlow()

    fun createGroup(
        name: String,
        emoji: String,
        onCreated: (String) -> Unit,
    ) {
        val uid = auth.currentUserId.value ?: return
        viewModelScope.launch {
            val input = NewGroup(name = name.ifBlank { "New group" }, baseCurrency = "USD", creatorUserId = uid, emoji = emoji)
            when (val result = groups.createGroup(input)) {
                is AppResult.Ok -> onCreated(result.value.id.value)
                is AppResult.Err -> _errors.send("Couldn't create the group. Please try again.")
            }
        }
    }
}

internal fun homeBalances(
    debts: List<Debt>,
    viewer: UserId,
): List<HomeBalance> =
    debts
        .filter { it.creditorUserId == viewer || it.debtorUserId == viewer }
        .groupBy { (it.creditorUserId == viewer) to it.currency }
        .map { (key, rows) -> HomeBalance(key.first, key.second, rows.sumOf { it.amountSubunits }) }
        .sortedWith(compareBy(HomeBalance::owedToViewer, HomeBalance::currency))

private fun Group.toCard(
    memberCount: Int,
    balances: List<HomeBalance>,
    hasExpenses: Boolean,
): GroupCardUi =
    GroupCardUi(
        id = id.value,
        emoji = emoji,
        name = name,
        members = memberCount,
        // A group with no expenses yet isn't "settled" — there's nothing to settle. Empty is its own state:
        // no chip, and an honest subtitle rather than a misleading "All settled up".
        status =
            when {
                !hasExpenses -> GroupBalanceStatus.Empty
                balances.any { !it.owedToViewer } -> GroupBalanceStatus.Owe
                balances.isNotEmpty() -> GroupBalanceStatus.Owed
                else -> GroupBalanceStatus.Settled
            },
        amount = null,
        balances = balances,
        last =
            when {
                !hasExpenses -> "No expenses yet"
                balances.any { !it.owedToViewer } && balances.any { it.owedToViewer } -> "You owe and you're owed"
                balances.any { !it.owedToViewer } -> "You owe"
                balances.any { it.owedToViewer } -> "You're owed"
                else -> "All settled up"
            },
    )

/**
 * Home's state from what Room holds plus whether the first pull has landed. Local rows always win so
 * offline-first content never waits on the network; only an empty Room consults [readiness].
 *
 * Anything put away (archived, settled history, Recently deleted) makes this [HomeUiState.Content] even
 * with nothing active, because the welcome screen Home then draws needs the counts for its put-away
 * chips. [HomeUiState.Empty] is the truly empty account, whose welcome has no chips.
 */
internal fun homeState(
    active: List<GroupCardUi>,
    archived: List<GroupCardUi>,
    deletedCount: Int,
    readiness: ListReadiness,
    now: Long = 0L,
    deletedOneTimeCount: Int = 0,
): HomeUiState =
    when {
        active.isNotEmpty() || archived.isNotEmpty() || deletedCount > 0 -> {
            val (history, live) = active.partition { it.quick?.inHistory(now) == true }
            HomeUiState.Content(
                active = live,
                archived = archived,
                deletedCount = deletedCount,
                history = history,
                deletedOneTimeCount = deletedOneTimeCount,
            )
        }

        else -> {
            when (readiness) {
                ListReadiness.Ready -> HomeUiState.Empty
                ListReadiness.Waiting -> HomeUiState.Loading
                is ListReadiness.Failed -> HomeUiState.Failed(readiness.offline)
            }
        }
    }
