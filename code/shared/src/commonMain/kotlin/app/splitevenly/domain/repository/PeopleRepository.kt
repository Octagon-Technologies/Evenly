package app.splitevenly.domain.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.group.BillPeople
import app.splitevenly.domain.people.CombinePlan
import app.splitevenly.domain.people.GroupLabel
import app.splitevenly.domain.people.MemberPair
import app.splitevenly.domain.people.NameLink
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.settlement.NetLeg
import app.splitevenly.domain.settlement.SettlementRecord
import app.splitevenly.domain.people.ScopeOption
import kotlinx.coroutines.flow.Flow

/** The People tab: who owes the viewer across every group, and the viewer's private name links. */
interface PeopleRepository {
    /** Who owes whom, narrowed to [scope]. [preview] is applied as if it had already been combined. */
    fun observePeople(
        me: UserId,
        scope: PeopleScope = PeopleScope.All,
        preview: CombinePlan? = null,
    ): Flow<PeopleSummary>

    /** Shows [pairs] as already merged until the server's own rows arrive. Held in memory only. */
    fun setCombining(pairs: List<MemberPair>)

    /** The group filter's options: All, then groups with money outstanding or a recent payment, then One-time. */
    fun observeScopeOptions(me: UserId): Flow<List<ScopeOption>>

    /** Every live bill in [me]'s groups with its people, for the name suggestions and making a group. */
    fun observeBillPeople(me: UserId): Flow<List<BillPeople>>

    /** [me]'s own live name links. */
    fun observeLinks(me: UserId): Flow<List<NameLink>>

    /** Name and emoji of every live group [me] is in, by id, for the "Same person?" cards. */
    fun observeGroupLabels(me: UserId): Flow<Map<String, GroupLabel>>

    /** Attach each of [userIds] (names typed by hand) to the person whose key is [personKey]. Returns the new links' ids. */
    suspend fun link(
        me: UserId,
        userIds: List<String>,
        personKey: String,
    ): List<String>

    /** "No": [userIds] are not the person [personKey]; the same-name suggestion stops appearing. Returns the new rows' ids. */
    suspend fun ruleOut(
        me: UserId,
        userIds: List<String>,
        personKey: String,
    ): List<String>

    /** Takes back exactly the rows [link] or [ruleOut] wrote. */
    suspend fun removeLinks(ids: List<String>)

    /** Detach [userId] from whoever it was linked to. Soft-deletes its links. */
    suspend fun unlink(
        me: UserId,
        userId: String,
    )

    /**
     * Records a net payment between the viewer and [person]: every leg of a
     * [app.splitevenly.domain.settlement.NetPayment], as one ordinary payment each, in [currency]. All legs
     * commit in one local transaction: the first refused leg rolls back every leg and is returned, so a retry
     * never repeats part of it. Returns the written payments in [legs] order.
     */
    suspend fun recordPayment(
        me: UserId,
        person: Person,
        currency: String,
        legs: List<NetLeg>,
        paymentApp: String? = null,
        /** Rates from the person's other currencies into [currency]: the legs then pay those shares too. */
        ratesToPayment: Map<String, Double> = emptyMap(),
        rateDate: String? = null,
    ): AppResult<List<SettlementRecord>>
}
