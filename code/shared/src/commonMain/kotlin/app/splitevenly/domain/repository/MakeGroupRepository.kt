package app.splitevenly.domain.repository

import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.group.BillPeople
import app.splitevenly.domain.group.DismissKind
import app.splitevenly.domain.group.Fold
import app.splitevenly.domain.group.SuggestionDismissal
import app.splitevenly.domain.people.NameLink
import kotlinx.coroutines.flow.Flow

/** What making a group (or undoing it) came to. */
sealed interface RegroupResult {
    data class Done(
        val groupId: GroupId,
    ) : RegroupResult

    /** Someone already moved one of these bills; [groupId] is where it went. */
    data class AlreadyMoved(
        val groupId: GroupId,
    ) : RegroupResult

    /** The group has been used as a group, so Back to one-time bills is no longer possible. */
    data object InUse : RegroupResult

    /** The move committed, but the updated ledger could not be pulled yet. */
    data object AwaitingSync : RegroupResult

    /** Needs the network, and there was none. Nothing changed. */
    data object Offline : RegroupResult

    /** The server refused; [code] is its reason, for logs. Nothing changed. */
    data class Refused(
        val code: String?,
    ) : RegroupResult
}

/** Making a group from one-time bills, and back (docs/features/make-group-from-bills.md). */
interface MakeGroupRepository {
    /** Every live bill in [me]'s groups with its people (one-time bills have [BillPeople.isOneTime]). */
    fun observeBills(me: UserId): Flow<List<BillPeople>>

    /** [me]'s own name links, which decide who is the same person across bills. */
    fun observeLinks(me: UserId): Flow<List<NameLink>>

    fun observeDismissals(me: UserId): Flow<List<SuggestionDismissal>>

    /** "Not now" or "Don't suggest" for one set of people; [billIds] are the bills shown at the time. */
    suspend fun dismiss(
        me: UserId,
        peopleKey: String,
        kind: DismissKind,
        billIds: Set<String>,
    )

    suspend fun makeGroup(
        me: UserId,
        name: String,
        emoji: String,
        baseCurrency: String,
        bills: List<BillPeople>,
        folds: List<Fold>,
    ): RegroupResult

    /** Whether "Back to one-time bills" is still offered for [groupId] (§2.7); false if it was not made from bills. */
    fun observeCanSplitBack(groupId: GroupId): Flow<Boolean>

    suspend fun splitBack(
        me: UserId,
        groupId: GroupId,
    ): RegroupResult
}
