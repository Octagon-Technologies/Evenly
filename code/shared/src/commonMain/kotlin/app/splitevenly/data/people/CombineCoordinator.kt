package app.splitevenly.data.people

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.remote.supabase.CombineGateway
import app.splitevenly.data.remote.supabase.CombineResponse
import app.splitevenly.domain.people.CombinePlan
import app.splitevenly.domain.people.MemberPair
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.platform.AppForeground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/** What the toast says. The first three can still be undone. */
sealed interface CombineNotice {
    data class Combined(
        val name: String,
    ) : CombineNotice

    data class NowYou(
        val name: String,
    ) : CombineNotice

    data object KeptApart : CombineNotice

    /** The server could not be reached, so nothing was combined. */
    data object Unreachable : CombineNotice

    /** Someone claimed, combined or removed one of them first. */
    data object Refused : CombineNotice

    val undoable: Boolean get() = this is Combined || this is NowYou || this === KeptApart
}

/**
 * Combines two people, or keeps them apart, with one chance to take it back
 * (`docs/features/combine-people.md`).
 *
 * Name links are written at once and Undo removes them again. Merging names inside a group cannot be
 * reversed on the server, so that one waits out the Undo first, and People shows the result meanwhile.
 * Dying inside the wait writes nothing. Lives outside any screen because confirming leaves the screen.
 */
@Suppress("LongParameterList") // The last four are test seams with production defaults.
class CombineCoordinator(
    private val people: PeopleRepository,
    /** Null in the offline build, where there is no server to merge anything on. */
    private val gateway: CombineGateway?,
    private val push: suspend (userId: String) -> AppResult<Unit> = { AppResult.Ok(Unit) },
    private val pull: suspend (userId: String) -> AppResult<Unit> = { AppResult.Ok(Unit) },
    private val appForeground: AppForeground? = null,
    private val clock: Clock = Clock.System,
    private val undoWindowMillis: Long = COMBINE_UNDO_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private class Pending(
        val undo: suspend () -> Unit,
        val commit: suspend () -> CombineNotice?,
    )

    private val _notice = MutableStateFlow<CombineNotice?>(null)
    val notice: StateFlow<CombineNotice?> = _notice.asStateFlow()

    private val lock = Mutex()
    private var pending: Pending? = null
    private var timer: Job? = null
    private var showing = emptyList<MemberPair>()

    /** [name] is who they are now called; [asMe] when the plan makes them the viewer. */
    suspend fun combine(
        me: UserId,
        plan: CombinePlan,
        name: String,
        asMe: Boolean = false,
    ) {
        val notice = if (asMe) CombineNotice.NowYou(name) else CombineNotice.Combined(name)
        offer(notice) {
            if (plan.pairs.isEmpty()) {
                val written = plan.link?.let { (userId, personId) -> people.link(me, listOf(userId), personId) }.orEmpty()
                Pending(undo = { people.removeLinks(written) }, commit = { null })
            } else {
                show(showing + plan.pairs)
                Pending(undo = { show(showing - plan.pairs.toSet()) }, commit = { merge(me, plan.pairs) })
            }
        }
    }

    /** "Same person" on a card: every other name hangs on the first. */
    suspend fun linkAll(
        me: UserId,
        userIds: List<String>,
        personKey: String,
        name: String,
    ) = offer(CombineNotice.Combined(name)) {
        val written = people.link(me, userIds, personKey)
        Pending(undo = { people.removeLinks(written) }, commit = { null })
    }

    /** "Different people": each pair is (name, person it is not). */
    suspend fun keepApart(
        me: UserId,
        pairs: List<Pair<String, String>>,
    ) = offer(CombineNotice.KeptApart) {
        val written = pairs.flatMap { (userId, personKey) -> people.ruleOut(me, listOf(userId), personKey) }
        Pending(undo = { people.removeLinks(written) }, commit = { null })
    }

    suspend fun undo() {
        lock.withLock {
            val p = pending ?: return
            pending = null
            timer?.cancel()
            p.undo()
            _notice.value = null
        }
    }

    /** One Undo at a time: starting another action settles the one before it. */
    private suspend fun offer(
        notice: CombineNotice,
        start: suspend () -> Pending,
    ) {
        settle()
        lock.withLock {
            pending = start()
            _notice.value = notice
            timer =
                scope.launch {
                    val away =
                        launch {
                            val fg = appForeground ?: return@launch
                            // It starts out false, so wait to have seen the app on screen before it can leave.
                            fg.state.dropWhile { !it }.first { !it }
                            settle()
                        }
                    delay(undoWindowMillis)
                    away.cancel()
                    settle()
                }
        }
    }

    private suspend fun settle() {
        val (p, finished) =
            lock.withLock {
                val p = pending ?: return
                pending = null
                _notice.value = null
                p to timer.also { timer = null }
            }
        // Not a child of the timer: settling is usually called from it, and the next action cancels it.
        scope.launch {
            val failure = p.commit() ?: return@launch
            _notice.value = failure
            delay(undoWindowMillis)
            // Only if nothing newer took the toast over.
            _notice.compareAndSet(failure, null)
        }
        // Last, because the timer is usually what is running this.
        finished?.cancel()
    }

    private suspend fun merge(
        me: UserId,
        pairs: List<MemberPair>,
    ): CombineNotice? {
        val failure = send(me, pairs)
        // With the rows still on their way, leave it showing: applying it to merged rows changes nothing.
        if (failure != null || pull(me.value) is AppResult.Ok) lock.withLock { show(showing - pairs.toSet()) }
        return failure
    }

    private suspend fun send(
        me: UserId,
        pairs: List<MemberPair>,
    ): CombineNotice? {
        val gateway = gateway ?: return CombineNotice.Unreachable
        // A bill added a moment ago must be merged with the rest.
        if (push(me.value) is AppResult.Err) return CombineNotice.Unreachable
        // The answer can be lost after the merge landed; asking again finds it done.
        val answer = ask(gateway, pairs) ?: ask(gateway, pairs) ?: return CombineNotice.Unreachable
        return if (answer.ok) null else CombineNotice.Refused
    }

    private suspend fun ask(
        gateway: CombineGateway,
        pairs: List<MemberPair>,
    ): CombineResponse? =
        try {
            gateway.combine(pairs, clock.nowEpochMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun show(pairs: List<MemberPair>) {
        showing = pairs
        people.setCombining(pairs)
    }
}

/** Android's `Toast.LENGTH_LONG`. */
const val COMBINE_UNDO_MS = 3_500L
