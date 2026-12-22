package app.splitevenly.data.remote.supabase

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Whether the first server pull for a user has landed. In-memory only. */
sealed interface HydrationState {
    data object NotStarted : HydrationState

    data object Pulling : HydrationState

    data object Done : HydrationState

    data class Failed(
        val offline: Boolean,
    ) : HydrationState
}

/** What a list screen may claim when Room has nothing to show. */
sealed interface ListReadiness {
    /** A pull has landed: an empty list is genuinely empty. */
    data object Ready : ListReadiness

    /** Not known yet: render a blank page, never the empty state. */
    data object Waiting : ListReadiness

    data class Failed(
        val offline: Boolean,
    ) : ListReadiness
}

/**
 * Tracks first-pull completion per user so "Room is empty" is never mistaken for "the account is empty".
 *
 * Keyed by user id instead of reset on sign-out, so a different account never inherits `Done`. State is
 * deliberately not persisted: a persisted flag would let an empty cache after a wipe claim the empty
 * state before the new pull lands. [pendingGroups] covers a group joined by link, whose rows exist on
 * the server but not on this device until the next successful pull.
 */
class HydrationTracker(
    private val assumeHydrated: Boolean = false,
    // App-lifetime, so a manual refresh is not cancelled half-way when the screen that asked goes away.
    private val refreshScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val phases = MutableStateFlow<Map<String, HydrationState>>(emptyMap())
    private val pendingGroups = MutableStateFlow<Map<String, ListReadiness>>(emptyMap())

    // Groups pending when each user's in-flight pull began. Only those are cleared when it lands: a pull
    // that started before a join cannot carry the joined group's rows.
    private val pendingAtPullStart = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private var puller: (suspend (String) -> AppResult<Unit>)? = null
    private var syncer: (suspend (String) -> AppResult<Unit>)? = null

    fun attachSyncer(syncNow: suspend (String) -> AppResult<Unit>) {
        syncer = syncNow
    }

    fun attachPuller(pull: suspend (String) -> AppResult<Unit>) {
        puller = pull
    }

    /** Re-run a full sync for [userId], e.g. from a "Try again" button. No-op without a sync engine. */
    suspend fun retry(userId: String) {
        syncer?.invoke(userId)
    }

    /**
     * Pull-to-refresh: a full sync for [userId] (push, then a network pull of every group), with its
     * result so the screen can say when it failed. Runs on [refreshScope], not the caller's: the caller
     * can stop waiting (leave the screen) without cancelling a sync that is half-way through. `Ok`
     * without a sync engine (offline/stub builds), where there is nothing to fetch.
     */
    suspend fun refresh(userId: String): AppResult<Unit> = refreshScope.async { syncer?.invoke(userId) ?: AppResult.Ok(Unit) }.await()

    /** Start hydration independently of the invite screen that just confirmed membership. */
    fun refreshDetached(userId: String) {
        refreshScope.launch { (puller ?: syncer)?.invoke(userId) }
    }

    fun observe(userId: String): Flow<HydrationState> =
        if (assumeHydrated) {
            flowOf(HydrationState.Done)
        } else {
            phases.map { it[userId] ?: HydrationState.NotStarted }.distinctUntilChanged()
        }

    fun observeUserReadiness(userId: String): Flow<ListReadiness> = observe(userId).map { readiness(it, groupPending = false) }

    /** The explicit join gate. Existing cached groups can keep their offline UI. */
    fun observePendingGroup(groupId: String): Flow<ListReadiness?> =
        pendingGroups.map { it[groupId] }.distinctUntilChanged()

    fun observeGroupReadiness(
        userId: String,
        groupId: String,
    ): Flow<ListReadiness> =
        combine(observe(userId), observePendingGroup(groupId)) { state, pending ->
            pending ?: readiness(state, groupPending = false)
        }

    fun markGroupPending(groupId: String) = pendingGroups.update { it + (groupId to ListReadiness.Waiting) }

    fun pullStarted(userId: String) {
        pendingAtPullStart.update { it + (userId to pendingGroups.value.keys) }
        pendingGroups.update { pending -> pending.mapValues { ListReadiness.Waiting } }
        setPhase(userId) { if (it == HydrationState.Done) it else HydrationState.Pulling }
    }

    /**
     * Drop everything known about [userId]. Called after sign-out wipes the cache: the same account
     * signing back in in this process must wait for a fresh pull rather than claim "empty" from a
     * `Done` that described rows which no longer exist.
     */
    fun forget(userId: String) {
        phases.update { it - userId }
        pendingAtPullStart.update { it - userId }
        pendingGroups.value = emptyMap()
    }

    fun pullFinished(
        userId: String,
        result: AppResult<Unit>,
        hydratedGroupIds: Set<String> = emptySet(),
    ) {
        val covered = pendingAtPullStart.value[userId].orEmpty()
        pendingAtPullStart.update { it - userId }
        when (result) {
            is AppResult.Ok -> {
                setPhase(userId) { HydrationState.Done }
                // A successful query can include no rows for a group (e.g. a declined membership).
                // Only groups actually fetched with an ACTIVE server membership are complete.
                pendingGroups.update { pending ->
                    (pending - (covered intersect hydratedGroupIds)).mapValues { (id, state) ->
                        if (id in covered) ListReadiness.Failed(offline = false) else state
                    }
                }
            }

            is AppResult.Err -> {
                val offline = result.error is AppError.Network
                // A hydrated session with nothing pending keeps its Done: a later blip must not blank a
                // list that was already known to be accurate.
                setPhase(userId) { if (it == HydrationState.Done) it else HydrationState.Failed(offline) }
                pendingGroups.update { pending ->
                    pending.mapValues { (id, state) ->
                        if (id in covered) ListReadiness.Failed(offline) else state
                    }
                }
            }
        }
    }

    private fun setPhase(
        userId: String,
        next: (HydrationState) -> HydrationState,
    ) = phases.update { it + (userId to next(it[userId] ?: HydrationState.NotStarted)) }

    companion object {
        fun readiness(
            state: HydrationState,
            groupPending: Boolean,
        ): ListReadiness =
            when {
                state is HydrationState.Failed -> ListReadiness.Failed(state.offline)
                state == HydrationState.Done && !groupPending -> ListReadiness.Ready
                else -> ListReadiness.Waiting
            }
    }
}
