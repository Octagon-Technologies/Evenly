package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.expense.DuplicateCandidate
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The expenses a new receipt might repeat (W4): this group's, plus every one-time split the user is in,
 * because a one-time split is its own hidden group and the same dinner is often entered as one by mistake.
 * Deleted expenses never arrive here (the DAO filters `deleted_at`). The payer is resolved to a name per
 * group, since each group has its own member list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberDuplicateCandidates(
    groupId: GroupId,
    userId: UserId?,
    expenses: ExpenseRepository,
    groups: GroupRepository,
): List<DuplicateCandidate> {
    val flow =
        remember(groupId, userId) {
            val quickIds: Flow<List<GroupId>> =
                if (userId == null) {
                    flowOf(emptyList())
                } else {
                    groups.observeGroupsForUser(userId).map { all -> all.filter { it.isQuick && it.id != groupId }.map { it.id } }
                        .distinctUntilChanged()
                }
            quickIds.flatMapLatest { ids ->
                val perGroup = (listOf(groupId) + ids).map { gid -> candidatesIn(gid, userId, expenses, groups) }
                combine(perGroup) { lists -> lists.toList().flatten() }
            }
        }
    val candidates by flow.collectAsStateWithLifecycle(emptyList())
    return candidates
}

private fun candidatesIn(
    gid: GroupId,
    me: UserId?,
    expenses: ExpenseRepository,
    groups: GroupRepository,
): Flow<List<DuplicateCandidate>> =
    combine(expenses.observeExpenses(gid), groups.observeMembers(gid)) { list, members ->
        list.map { e ->
            val payer = e.payerUserId
            DuplicateCandidate(
                expenseId = e.id.value,
                groupId = gid.value,
                title = e.title,
                amountSubunits = e.amountSubunits,
                currency = e.currency,
                expenseDate = e.expenseDate,
                payerName =
                    when {
                        payer == null -> null
                        payer == me -> "You"
                        else -> members.firstOrNull { it.userId == payer }?.displayName
                    },
            )
        }
    }
