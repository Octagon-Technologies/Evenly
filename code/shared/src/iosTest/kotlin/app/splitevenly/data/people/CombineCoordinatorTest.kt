package app.splitevenly.data.people

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.ExpenseEntity
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.ShareEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import app.splitevenly.data.remote.supabase.CombineGateway
import app.splitevenly.data.remote.supabase.CombineResponse
import app.splitevenly.data.repository.PeopleRepositoryImpl
import app.splitevenly.data.repository.SettlementRepositoryImpl
import app.splitevenly.domain.people.CombinePlan
import app.splitevenly.domain.people.LinkKind
import app.splitevenly.domain.people.MemberPair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CombineCoordinatorTest {
    private lateinit var db: EvenlyDatabase
    private lateinit var people: PeopleRepositoryImpl
    private val me = UserId("me")
    private val sent = mutableListOf<List<MemberPair>>()
    private val pair = MemberPair("flat", "maya2", "maya1")
    private val plan = CombinePlan(listOf(pair), null)

    @BeforeTest
    fun setUp() =
        runBlocking {
            db = inMemoryTestDatabase()
            people = PeopleRepositoryImpl(db.peopleDao(), db.personLinkDao(), SettlementRepositoryImpl(db.settlementDao(), db.shareDao()), db)
            db.groupDao().upsert(GroupEntity(id = "flat", name = "Flat", inviteToken = "t", createdAt = 1, createdBy = "me", updatedAt = 1))
            for (id in listOf("me", "maya1", "maya2")) {
                db.userDao().upsert(UserEntity(id = id, displayName = id, isPlaceholder = id != "me", createdAt = 1, updatedAt = 1))
                db.memberDao().upsert(MemberEntity(id = "m-$id", groupId = "flat", userId = id, joinedAt = 1, createdAt = 1, updatedAt = 1))
            }
        }

    @AfterTest
    fun tearDown() = db.close()

    private fun coordinator(
        windowMs: Long = 150,
        pull: AppResult<Unit> = AppResult.Ok(Unit),
        answer: () -> CombineResponse = { CombineResponse(ok = true) },
    ) = CombineCoordinator(
        people = people,
        gateway =
            CombineGateway { pairs, _ ->
                sent += pairs
                answer()
            },
        pull = { pull },
        undoWindowMillis = windowMs,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    private suspend fun names() = people.observePeople(me).first().everyone.map { it.key }.toSet()

    private suspend fun CombineCoordinator.waitFor(test: (CombineNotice?) -> Boolean) = withTimeout(5_000) { notice.first(test) }

    @Test
    fun aGroupMergeShowsAtOnceAndIsSentOnlyAfterTheUndoWindow() =
        runBlocking {
            // Real time, and this test pays for the cold database: 150 ms ran out before the checks below did.
            val c = coordinator(windowMs = 2_000)
            c.combine(me, plan, "Maya")
            assertEquals(CombineNotice.Combined("Maya"), c.notice.value)
            assertEquals(setOf("maya1"), names())
            assertTrue(sent.isEmpty())
            withTimeout(10_000) { while (sent.isEmpty()) delay(10) }
            assertEquals(listOf(listOf(pair)), sent)
        }

    @Test
    fun undoSendsNothingAndBringsBothBack() =
        runBlocking {
            val c = coordinator()
            c.combine(me, plan, "Maya")
            c.undo()
            assertNull(c.notice.value)
            assertEquals(setOf("maya1", "maya2"), names())
            delay(400)
            assertTrue(sent.isEmpty())
        }

    @Test
    fun aRefusalOrALostConnectionPutsThemBackAndSaysSo() =
        runBlocking {
            val refused = coordinator { CombineResponse(ok = false, code = "CHANGED") }
            refused.combine(me, plan, "Maya")
            refused.waitFor { it == CombineNotice.Refused }
            assertEquals(setOf("maya1", "maya2"), names())

            val offline = coordinator { error("no network") }
            offline.combine(me, plan, "Maya")
            offline.waitFor { it == CombineNotice.Unreachable }
            assertEquals(setOf("maya1", "maya2"), names())
        }

    @Test
    fun aLostAnswerIsAskedAgain() =
        runBlocking {
            var calls = 0
            val c = coordinator { if (++calls == 1) error("lost") else CombineResponse(ok = true) }
            c.combine(me, plan, "Maya")
            withTimeout(5_000) { while (calls < 2) delay(10) }
            assertNull(c.notice.value)
        }

    @Test
    fun itStaysCombinedWhileTheMergedRowsAreStillComing() =
        runBlocking {
            val c = coordinator(pull = AppResult.Err(AppError.SessionExpired))
            c.combine(me, plan, "Maya")
            withTimeout(5_000) { while (sent.isEmpty()) delay(10) }
            delay(100)
            assertEquals(setOf("maya1"), names())
        }

    @Test
    fun undoingDifferentPeopleRemovesOnlyThatAnswer() =
        runBlocking {
            people.ruleOut(me, listOf("maya2"), "someone-else")
            val c = coordinator()
            c.keepApart(me, listOf("maya2" to "maya1"))
            assertEquals(CombineNotice.KeptApart, c.notice.value)
            assertEquals(2, people.observeLinks(me).first().size)
            c.undo()
            assertEquals(listOf("someone-else"), people.observeLinks(me).first().map { it.personId })
        }

    @Test
    fun aSecondActionSettlesTheFirstAndGetsItsOwnFullWindow() =
        runBlocking {
            val c = coordinator(windowMs = 600)
            c.combine(me, plan, "Maya")
            delay(400)
            c.combine(me, CombinePlan(emptyList(), "maya1" to "wilson"), "Wilson")
            delay(400)
            // Past the first window, inside the second.
            assertEquals(listOf(listOf(pair)), sent)
            assertEquals(CombineNotice.Combined("Wilson"), c.notice.value)
            c.undo()
            assertTrue(people.observeLinks(me).first().none { it.kind == LinkKind.SAME })
        }
}
