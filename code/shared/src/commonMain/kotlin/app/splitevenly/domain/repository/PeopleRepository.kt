package app.splitevenly.domain.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.group.BillPeople
import app.splitevenly.domain.people.GroupLabel
import app.splitevenly.domain.people.NameLink
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.ScopeOption
import kotlinx.coroutines.flow.Flow

/** The People tab: who owes the viewer across every group, and the viewer's private name links. */
interface PeopleRepository {
    /** Who owes whom, narrowed to [scope]. */
    fun observePeople(
        me: UserId,
        scope: PeopleScope = PeopleScope.All,
    ): Flow<PeopleSummary>

    /** The group filter's options: All, then groups with money outstanding or a recent payment, then One-time. */
    fun observeScopeOptions(me: UserId): Flow<List<ScopeOption>>

    /** Every live bill in [me]'s groups with its people, for the name suggestions and making a group. */
    fun observeBillPeople(me: UserId): Flow<List<BillPeople>>

    /** [me]'s own live name links. */
    fun observeLinks(me: UserId): Flow<List<NameLink>>

    /** Name and emoji of every live group [me] is in, by id, for the "Same person?" cards. */
    fun observeGroupLabels(me: UserId): Flow<Map<String, GroupLabel>>

    /** Attach each of [userIds] (names typed by hand) to the person whose key is [personKey]. */
    suspend fun link(
        me: UserId,
        userIds: List<String>,
        personKey: String,
    )

    /** "No": [userIds] are not the person [personKey]; the same-name suggestion stops appearing. */
    suspend fun ruleOut(
        me: UserId,
        userIds: List<String>,
        personKey: String,
    )

    /** Detach [userId] from whoever it was linked to. Soft-deletes its links. */
    suspend fun unlink(
        me: UserId,
        userId: String,
    )

    /**
     * Records that [person] paid the viewer, or with [viewerPaid] that the viewer paid [person], as one
     * ordinary payment per group in [split] (group id to amount, in [currency]). Each allocates oldest-first inside its group. All legs commit in one local
     * transaction: the first refused leg rolls back every leg and is returned, so a retry never repeats part
     * of the transfer.
     */
    suspend fun recordPayment(
        me: UserId,
        person: Person,
        currency: String,
        split: Map<String, Long>,
        viewerPaid: Boolean = false,
    ): AppResult<Unit>
}
