package app.splitevenly.data.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.GroupSuggestionDismissalDao
import app.splitevenly.data.db.dao.RegroupDao
import app.splitevenly.data.db.entity.GroupSuggestionDismissalEntity
import app.splitevenly.data.remote.supabase.RegroupGateway
import app.splitevenly.data.remote.supabase.RegroupResponse
import app.splitevenly.data.remote.supabase.SyncEngine
import app.splitevenly.domain.group.AllocationRef
import app.splitevenly.domain.group.BillPeople
import app.splitevenly.domain.group.DismissKind
import app.splitevenly.domain.group.Fold
import app.splitevenly.domain.group.SuggestionDismissal
import app.splitevenly.domain.group.canSplitBack
import app.splitevenly.domain.people.NameLink
import app.splitevenly.domain.repository.MakeGroupRepository
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.repository.RegroupResult
import app.splitevenly.newId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlin.time.Clock

/**
 * The moves are server RPCs, not Room writes (brief §2.4): this device's pending writes go up first so the
 * server moves what the user sees, and a pull afterwards brings the moved rows down. [gateway] and
 * [sync] are null in the offline build, where there is no server to move anything on.
 */
class MakeGroupRepositoryImpl(
    private val people: PeopleRepository,
    private val dismissalDao: GroupSuggestionDismissalDao,
    private val regroupDao: RegroupDao,
    private val gateway: RegroupGateway?,
    private val sync: SyncEngine?,
    private val clock: Clock = Clock.System,
) : MakeGroupRepository {
    private val moveIds = mutableMapOf<Pair<UserId, List<String>>, String>()
    private val awaitingPull = mutableMapOf<Pair<UserId, String>, RegroupResult>()

    override fun observeBills(me: UserId): Flow<List<BillPeople>> = people.observeBillPeople(me)

    override fun observeLinks(me: UserId): Flow<List<NameLink>> = people.observeLinks(me)

    override fun observeDismissals(me: UserId): Flow<List<SuggestionDismissal>> =
        dismissalDao.observeLive(me.value).map { rows ->
            rows.map {
                SuggestionDismissal(
                    peopleKey = it.peopleKey,
                    kind = if (it.kind == GroupSuggestionDismissalEntity.KIND_NEVER) DismissKind.NEVER else DismissKind.NOT_NOW,
                    seenExpenseIds =
                        it.seenExpenseIds
                            .split(",")
                            .filter(String::isNotEmpty)
                            .toSet(),
                )
            }
        }

    override suspend fun dismiss(
        me: UserId,
        peopleKey: String,
        kind: DismissKind,
        billIds: Set<String>,
    ) {
        val now = clock.nowEpochMillis()
        val existing = dismissalDao.find(me.value, peopleKey)
        dismissalDao.upsertAll(
            listOf(
                GroupSuggestionDismissalEntity(
                    id = existing?.id ?: newId(),
                    ownerUserId = me.value,
                    peopleKey = peopleKey,
                    kind =
                        if (kind ==
                            DismissKind.NEVER
                        ) {
                            GroupSuggestionDismissalEntity.KIND_NEVER
                        } else {
                            GroupSuggestionDismissalEntity.KIND_NOT_NOW
                        },
                    seenExpenseIds = billIds.sorted().joinToString(","),
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                    rowVersion = (existing?.rowVersion ?: 0) + 1,
                    deletedAt = null,
                ),
            ),
        )
    }

    override suspend fun makeGroup(
        me: UserId,
        name: String,
        emoji: String,
        baseCurrency: String,
        bills: List<BillPeople>,
        folds: List<Fold>,
    ): RegroupResult {
        val gateway = gateway ?: return RegroupResult.Offline
        val sources = bills.map { it.groupId }.distinct().sorted()
        val key = me to sources
        val groupId = moveIds.getOrPut(key) { newId() }
        val result =
            regroup(me, groupId) {
                gateway.makeGroup(
                    groupId = groupId,
                    name = name,
                    emoji = emoji,
                    baseCurrency = baseCurrency,
                    sourceGroupIds = sources,
                    folds = folds.map { it.fromUserId to it.toUserId },
                    now = clock.nowEpochMillis(),
                )
            }
        if (result != RegroupResult.AwaitingSync && result != RegroupResult.Offline) moveIds.remove(key)
        return result
    }

    override fun observeCanSplitBack(groupId: GroupId): Flow<Boolean> =
        combine(
            regroupDao.observeMovedBillIds(groupId.value),
            regroupDao.observeExpenseIds(groupId.value),
            regroupDao.observeAllocationBills(groupId.value),
        ) { moved, expenses, allocations ->
            moved.isNotEmpty() &&
                canSplitBack(moved.toSet(), expenses.toSet(), allocations.map { AllocationRef(it.settlementId, it.expenseId) })
        }

    override suspend fun splitBack(
        me: UserId,
        groupId: GroupId,
    ): RegroupResult {
        val gateway = gateway ?: return RegroupResult.Offline
        return regroup(me, "undo:" + groupId.value) { gateway.splitBack(groupId.value, clock.nowEpochMillis()) }
    }

    private suspend fun regroup(
        me: UserId,
        operationId: String,
        call: suspend () -> RegroupResponse,
    ): RegroupResult {
        val key = me to operationId
        awaitingPull[key]?.let { committed ->
            if (sync?.pull(me.value) is AppResult.Err) return RegroupResult.AwaitingSync
            awaitingPull.remove(key)
            return committed
        }
        // Pending writes first: a name typed or a payment recorded a moment ago must move with its bill.
        if (sync?.push(me.value) is AppResult.Err) return RegroupResult.Offline
        val response =
            try {
                call()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return RegroupResult.Offline
            }
        val result =
            when {
                response.ok -> RegroupResult.Done(GroupId(response.groupId.orEmpty()))
                response.code == "ALREADY_MOVED" && response.groupId != null -> RegroupResult.AlreadyMoved(GroupId(response.groupId))
                response.code == "IN_USE" -> RegroupResult.InUse
                else -> RegroupResult.Refused(response.code)
            }
        if (result is RegroupResult.Done || result is RegroupResult.AlreadyMoved) {
            // Bring the moved rows down now rather than on the next tick, so the screen that follows has them.
            if (sync?.pull(me.value) is AppResult.Err) {
                awaitingPull[key] = result
                return RegroupResult.AwaitingSync
            }
        }
        return result
    }
}
