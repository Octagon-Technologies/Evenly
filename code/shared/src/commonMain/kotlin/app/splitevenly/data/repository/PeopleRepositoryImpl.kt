package app.splitevenly.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.localIsoDate
import app.splitevenly.core.time.localToday
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.dao.PeopleDao
import app.splitevenly.data.db.dao.PersonLinkDao
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.PersonLinkEntity
import app.splitevenly.data.db.projection.PeopleLineRow
import app.splitevenly.data.db.projection.PeoplePaymentRow
import app.splitevenly.domain.group.BillPeople
import app.splitevenly.domain.group.BillPerson
import app.splitevenly.domain.people.CombinePlan
import app.splitevenly.domain.people.GroupLabel
import app.splitevenly.domain.people.LinkKind
import app.splitevenly.domain.people.MemberPair
import app.splitevenly.domain.people.NameLink
import app.splitevenly.domain.people.PeopleLine
import app.splitevenly.domain.people.PeoplePayment
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.RosterEntry
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.domain.people.buildPeople
import app.splitevenly.domain.people.scopeOptions
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.domain.settlement.ExtraMoney
import app.splitevenly.domain.settlement.NetLeg
import app.splitevenly.domain.settlement.NewSettlement
import app.splitevenly.domain.settlement.SettlementRecord
import app.splitevenly.domain.settlement.ShareDebt
import app.splitevenly.domain.settlement.spreadExtra
import app.splitevenly.newId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

class PeopleRepositoryImpl(
    private val peopleDao: PeopleDao,
    private val linkDao: PersonLinkDao,
    private val settlements: SettlementRepository,
    private val db: EvenlyDatabase,
    private val clock: Clock = Clock.System,
) : PeopleRepository {
    private val combining = MutableStateFlow(emptyList<MemberPair>())

    override fun setCombining(pairs: List<MemberPair>) {
        combining.value = pairs
    }

    override fun observePeople(
        me: UserId,
        scope: PeopleScope,
        preview: CombinePlan?,
    ): Flow<PeopleSummary> =
        combine(
            peopleDao.observeLines(me.value),
            peopleDao.observeRoster(me.value),
            linkDao.observeLive(me.value),
            peopleDao.observeClaimedPlaceholders(me.value),
            combine(peopleDao.observePayments(me.value), combining, ::Pair),
        ) { lines, roster, links, claimed, (payments, pairs) ->
            buildPeople(
                me = me.value,
                lines = peopleLines(lines, payments),
                roster = roster.map { RosterEntry(it.groupId, it.groupName, it.groupEmoji, it.userId, it.displayName, it.isPlaceholder) },
                links =
                    links.map { it.toNameLink() } +
                        listOfNotNull(preview?.link?.let { (userId, personId) -> NameLink("preview", userId, personId, LinkKind.SAME) }),
                claimedBy = claimed.associate { it.placeholderId to it.claimedBy },
                scope = scope,
                combining = pairs + preview?.pairs.orEmpty(),
                payments =
                    payments.map {
                        PeoplePayment(
                            groupId = it.groupId,
                            fromUserId = it.fromUserId,
                            toUserId = it.toUserId,
                            currency = it.currency,
                            amountSubunits = it.amountSubunits,
                            settledAt = it.settledAt,
                            day = localIsoDate(it.settledAt),
                            linkId = it.linkId,
                        )
                    },
                today = LocalDate.parse(clock.localToday()),
            )
        }

    override fun observeScopeOptions(me: UserId): Flow<List<ScopeOption>> =
        combine(
            peopleDao.observeLines(me.value),
            peopleDao.observePayments(me.value),
            peopleDao.observeLastPayments(me.value),
        ) { lines, payments, lastPayments ->
            val zone = TimeZone.currentSystemDefault()
            scopeOptions(
                me = me.value,
                lines = peopleLines(lines, payments),
                today = LocalDate.parse(clock.localToday()),
                lastPaymentDays =
                    lastPayments.associate {
                        it.groupId to
                            Instant
                                .fromEpochMilliseconds(it.lastAt)
                                .toLocalDateTime(zone)
                                .date
                                .toString()
                    },
            )
        }

    override fun observeBillPeople(me: UserId): Flow<List<BillPeople>> =
        peopleDao.observeBillPeople(me.value).map { rows ->
            rows.groupBy { it.expenseId }.values.map { bill ->
                val first = bill.first()
                BillPeople(
                    groupId = first.groupId,
                    expenseId = first.expenseId,
                    title = first.title,
                    date = first.expenseDate,
                    createdAt = first.expenseCreatedAt,
                    people =
                        bill.distinctBy { it.userId }.map {
                            BillPerson(it.userId, it.displayName.orEmpty(), it.isPlaceholder, it.userCreatedAt)
                        },
                    isOneTime = first.groupKind == GroupEntity.KIND_QUICK,
                    amountSubunits = first.amountSubunits,
                    currency = first.currency,
                    groupName = first.groupName,
                    groupEmoji = first.groupEmoji,
                )
            }
        }

    override fun observeLinks(me: UserId): Flow<List<NameLink>> =
        linkDao.observeLive(me.value).map { links -> links.map { it.toNameLink() } }

    override fun observeGroupLabels(me: UserId): Flow<Map<String, GroupLabel>> =
        peopleDao.observeRoster(me.value).map { roster ->
            roster.associate {
                it.groupId to GroupLabel(it.groupId, it.groupName, it.groupEmoji, it.groupKind == GroupEntity.KIND_QUICK, it.groupCurrency)
            }
        }

    override suspend fun link(
        me: UserId,
        userIds: List<String>,
        personKey: String,
    ) = write(me, userIds, personKey, PersonLinkEntity.KIND_SAME)

    override suspend fun ruleOut(
        me: UserId,
        userIds: List<String>,
        personKey: String,
    ) = write(me, userIds, personKey, PersonLinkEntity.KIND_NOT_SAME)

    private suspend fun write(
        me: UserId,
        userIds: List<String>,
        personKey: String,
        kind: String,
    ): List<String> {
        val now = clock.nowEpochMillis()
        val existing = linkDao.live(me.value)
        val rows =
            userIds.distinct().filter { it != personKey }.mapNotNull { id ->
                // Re-linking an already linked pair is a no-op rather than a second row.
                if (existing.any { it.userId == id && it.personId == personKey && it.kind == kind }) return@mapNotNull null
                PersonLinkEntity(
                    id = newId(),
                    ownerUserId = me.value,
                    userId = id,
                    personId = personKey,
                    kind = kind,
                    createdAt = now,
                    updatedAt = now,
                )
            }
        if (rows.isNotEmpty()) linkDao.upsertAll(rows)
        return rows.map { it.id }
    }

    override suspend fun removeLinks(ids: List<String>) {
        if (ids.isNotEmpty()) linkDao.softDelete(ids, clock.nowEpochMillis())
    }

    override suspend fun unlink(
        me: UserId,
        userId: String,
    ) {
        val ids =
            linkDao
                .live(me.value)
                .filter { it.kind == PersonLinkEntity.KIND_SAME && (it.userId == userId || it.personId == userId) }
                .map { it.id }
        if (ids.isNotEmpty()) linkDao.softDelete(ids, clock.nowEpochMillis())
    }

    override suspend fun recordPayment(
        me: UserId,
        person: Person,
        currency: String,
        legs: List<NetLeg>,
        paymentApp: String?,
        ratesToPayment: Map<String, Double>,
        rateDate: String?,
    ): AppResult<List<SettlementRecord>> {
        // Only the side that moved cash went through the app; the other legs are the cancel-out.
        val linkId = if (legs.size > 1) newId() else null
        val viewerPaidCash = legs.sumOf { if (it.viewerPays) it.amountSubunits else -it.amountSubunits } > 0
        return db.useWriterConnection { writer ->
            writer.immediateTransaction<AppResult<List<SettlementRecord>>> {
                AppResult.Ok(
                    legs.map { leg ->
                        val memberId =
                            (person.groups + person.youOweGroups)
                                .firstOrNull { it.groupId == leg.groupId && (it.currency == currency || it.currency in ratesToPayment) }
                                ?.memberUserId
                                ?: person.extraHome?.takeIf { it.groupId == leg.groupId }?.memberUserId
                                ?: rollback(AppResult.Err(AppError.Validation(mapOf("group" to AppError.Validation.Reason.OutOfRange))))
                        val them = UserId(memberId)
                        val app = paymentApp?.takeIf { leg.viewerPays == viewerPaidCash }
                        val result =
                            settlements.applySettlement(
                                NewSettlement(
                                    groupId = GroupId(leg.groupId),
                                    fromUserId = if (leg.viewerPays) me else them,
                                    toUserId = if (leg.viewerPays) them else me,
                                    paymentCurrency = currency,
                                    paymentAmountSubunits = leg.amountSubunits,
                                    createdBy = me,
                                    expenseIds = leg.expenseIds.map(::ExpenseId),
                                    paymentApp = app,
                                    deepLinkAttempted = app != null,
                                    deepLinkSucceeded = if (app != null) true else null,
                                    linkId = linkId,
                                    extraSubunits = leg.extraSubunits,
                                    ratesToPayment = ratesToPayment,
                                    rateDate = rateDate,
                                ),
                            )
                        when (result) {
                            is AppResult.Ok -> result.value
                            is AppResult.Err -> rollback(result)
                        }
                    },
                )
            }
        }
    }
}

/** The viewer's shares once extra money is used, plus a line for any that is left: it is owed back like a share. */
private fun peopleLines(
    rows: List<PeopleLineRow>,
    payments: List<PeoplePaymentRow>,
): List<PeopleLine> {
    val extras = payments.filter { it.extraSubunits > 0L }
    val spread =
        spreadExtra(
            rows.map {
                ShareDebt(
                    it.shareId,
                    it.groupId,
                    it.debtorUserId,
                    it.creditorUserId,
                    it.currency,
                    it.expenseDate,
                    it.expenseId,
                    it.remainingSubunits,
                )
            },
            extras.map { ExtraMoney(it.groupId, it.fromUserId, it.toUserId, it.currency, it.extraSubunits, localIsoDate(it.settledAt)) },
        )
    // Extra always comes from a payment or an overpaid share, so its group is in one of the two.
    val groups =
        extras.associate { it.groupId to Triple(it.groupName, it.groupEmoji, it.groupKind) } +
            rows.associate { it.groupId to Triple(it.groupName, it.groupEmoji, it.groupKind) }
    return rows.map { it.toPeopleLine(spread.remainingByShare[it.shareId] ?: 0L, spread.coveredByShare[it.shareId] ?: 0L) } +
        spread.left.map { extra ->
            val (name, emoji, kind) = groups.getValue(extra.groupId)
            PeopleLine(
                groupId = extra.groupId,
                groupName = name,
                groupEmoji = emoji,
                isQuick = kind == GroupEntity.KIND_QUICK,
                expenseId = "extra-${extra.groupId}-${extra.currency}-${extra.fromUserId}-${extra.toUserId}",
                title = "",
                expenseDate = extra.day,
                currency = extra.currency,
                debtorUserId = extra.toUserId,
                creditorUserId = extra.fromUserId,
                remainingSubunits = extra.amountSubunits,
                isExtra = true,
            )
        }
}

private fun PeopleLineRow.toPeopleLine(
    remaining: Long,
    covered: Long,
): PeopleLine =
    PeopleLine(
        groupId = groupId,
        groupName = groupName,
        groupEmoji = groupEmoji,
        isQuick = groupKind == GroupEntity.KIND_QUICK,
        expenseId = expenseId,
        title = title,
        expenseDate = expenseDate,
        currency = currency,
        debtorUserId = debtorUserId,
        creditorUserId = creditorUserId,
        remainingSubunits = remaining,
        owedSubunits = owedSubunits,
        coveredSubunits = covered,
    )

private fun PersonLinkEntity.toNameLink(): NameLink =
    NameLink(id, userId, personId, if (kind == PersonLinkEntity.KIND_NOT_SAME) LinkKind.NOT_SAME else LinkKind.SAME)
