package app.splitevenly.data.repository

import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.ExpenseEntity
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.SettlementAllocationEntity
import app.splitevenly.data.db.entity.SettlementEntity
import app.splitevenly.data.db.entity.ShareEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import app.splitevenly.domain.group.DismissKind
import app.splitevenly.domain.repository.RegroupResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The device side of make-a-group (docs/features/make-group-from-bills.md): what hides, what the undo reads. */
class MakeGroupRepositoryTest {
    private lateinit var db: EvenlyDatabase
    private lateinit var repo: MakeGroupRepositoryImpl
    private val me = UserId("u1")

    @BeforeTest
    fun setUp() {
        db = inMemoryTestDatabase()
        repo =
            MakeGroupRepositoryImpl(
                people =
                    PeopleRepositoryImpl(
                        db.peopleDao(),
                        db.personLinkDao(),
                        SettlementRepositoryImpl(db.settlementDao(), db.shareDao(), clockAt("2026-11-26")),
                        db,
                    ),
                dismissalDao = db.groupSuggestionDismissalDao(),
                regroupDao = db.regroupDao(),
                gateway = null,
                sync = null,
                clock = clockAt("2026-11-26"),
            )
    }

    @AfterTest
    fun tearDown() = db.close()

    private suspend fun group(
        id: String,
        kind: String = GroupEntity.KIND_QUICK,
        mergedInto: String? = null,
        splitBackAt: Long? = null,
    ) {
        db.groupDao().upsert(
            GroupEntity(
                id = id,
                name = id,
                inviteToken = "t-$id",
                createdAt = 1,
                createdBy = me.value,
                updatedAt = 1,
                kind = kind,
                mergedIntoGroupId = mergedInto,
                splitBackAt = splitBackAt,
            ),
        )
        db.memberDao().upsert(
            MemberEntity(id = "m-$id", groupId = id, userId = me.value, joinedAt = 1, createdAt = 1, updatedAt = 1),
        )
    }

    private suspend fun expense(
        id: String,
        groupId: String,
        deletedAt: Long? = null,
    ) {
        db.expenseDao().upsert(
            ExpenseEntity(
                id = id,
                groupId = groupId,
                title = id,
                amountSubunits = 1_000,
                currency = "USD",
                payerUserId = me.value,
                expenseDate = "2026-11-20",
                splitMode = "EVEN",
                createdBy = me.value,
                createdAt = 1,
                updatedAt = 1,
                deletedAt = deletedAt,
            ),
        )
    }

    private suspend fun moved(
        expenseId: String,
        groupId: String,
    ) = db.historyEventDao().upsert(
        HistoryEventEntity(id = "h-$expenseId", expenseId = expenseId, groupId = groupId, type = "MOVED_TO_GROUP", createdAt = 2),
    )

    @Test
    fun retiredGroupsLeaveEveryList() =
        runTest {
            group("q1", mergedInto = "g")
            group("g", kind = GroupEntity.KIND_GROUP, splitBackAt = 5)
            group("q2")
            assertEquals(
                listOf("q2"),
                db
                    .groupDao()
                    .observeGroupsForUser(me.value)
                    .first()
                    .map { it.id },
            )
            assertTrue(
                db
                    .groupDao()
                    .observeDeletedGroupsForUser(me.value, 0)
                    .first()
                    .isEmpty(),
            )
        }

    @Test
    fun splitBackStaysUntilTheGroupIsUsed() =
        runTest {
            group("g", kind = GroupEntity.KIND_GROUP)
            expense("e1", "g")
            expense("e2", "g")
            moved("e1", "g")
            moved("e2", "g")
            assertTrue(repo.observeCanSplitBack(GroupId("g")).first())

            // A payment on one moved bill keeps it.
            db.expenseDao().upsertShares(
                listOf(
                    ShareEntity(id = "s1", expenseId = "e1", userId = "bob", shareOwedSubunits = 500, createdAt = 1, updatedAt = 1),
                    ShareEntity(id = "s2", expenseId = "e2", userId = "bob", shareOwedSubunits = 500, createdAt = 1, updatedAt = 1),
                ),
            )
            pay("p1", "s1")
            assertTrue(repo.observeCanSplitBack(GroupId("g")).first())

            // A payment over two moved bills ends it.
            pay("p2", "s1", "s2")
            assertFalse(repo.observeCanSplitBack(GroupId("g")).first())
        }

    @Test
    fun anAddedExpenseEndsSplitBackEvenOnceDeleted() =
        runTest {
            group("g", kind = GroupEntity.KIND_GROUP)
            expense("e1", "g")
            moved("e1", "g")
            expense("x", "g", deletedAt = 3)
            assertFalse(repo.observeCanSplitBack(GroupId("g")).first())
        }

    @Test
    fun aGroupNotMadeFromBillsNeverOffersIt() =
        runTest {
            group("g", kind = GroupEntity.KIND_GROUP)
            expense("e1", "g")
            assertFalse(repo.observeCanSplitBack(GroupId("g")).first())
        }

    @Test
    fun dismissingTwiceKeepsOneRowPerSetOfPeople() =
        runTest {
            repo.dismiss(me, "p:a|p:b", DismissKind.NOT_NOW, setOf("e2", "e1"))
            repo.dismiss(me, "p:a|p:b", DismissKind.NEVER, setOf("e1"))
            val all = repo.observeDismissals(me).first()
            assertEquals(1, all.size)
            assertEquals(DismissKind.NEVER, all.single().kind)
            assertEquals(setOf("e1"), all.single().seenExpenseIds)
        }

    @Test
    fun withNoServerTheMoveSaysOffline() =
        runTest {
            assertEquals(RegroupResult.Offline, repo.makeGroup(me, "Trip", "🏔️", "USD", emptyList(), emptyList()))
            assertEquals(RegroupResult.Offline, repo.splitBack(me, GroupId("g")))
        }

    private suspend fun pay(
        id: String,
        vararg shareIds: String,
    ) {
        db.settlementDao().upsert(
            SettlementEntity(
                id = id,
                groupId = "g",
                fromUserId = "bob",
                toUserId = me.value,
                paymentCurrency = "USD",
                paymentAmountSubunits = 100,
                settledAt = 3,
                createdBy = me.value,
                createdAt = 3,
                updatedAt = 3,
            ),
        )
        db.settlementDao().upsertAllocations(
            shareIds.map {
                SettlementAllocationEntity(
                    id = "$id-$it",
                    settlementId = id,
                    groupId = "g",
                    shareId = it,
                    appliedAmountSubunits = 50,
                    appliedCurrency = "USD",
                    createdAt = 3,
                )
            },
        )
    }
}
