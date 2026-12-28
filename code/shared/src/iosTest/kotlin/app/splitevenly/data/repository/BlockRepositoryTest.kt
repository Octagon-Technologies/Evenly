package app.splitevenly.data.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.auth.StubAuthSession
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.ReceiptEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import app.splitevenly.domain.expense.EditExpense
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.expense.NewExpense
import app.splitevenly.domain.expense.NewShare
import app.splitevenly.domain.moderation.HIDDEN_BILL_NAME
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A block hides names and photos on this phone, changes no money, and never reaches the stored bill. */
class BlockRepositoryTest {
    private lateinit var db: EvenlyDatabase
    private lateinit var auth: StubAuthSession
    private lateinit var blocks: BlockRepositoryImpl
    private lateinit var expenses: ExpenseRepositoryImpl
    private lateinit var activity: ActivityRepositoryImpl

    private val gid = GroupId("g1")
    private val bob = UserId("bob")

    @BeforeTest
    fun setUp() {
        db = inMemoryTestDatabase()
        auth = StubAuthSession(db.userDao())
        blocks = BlockRepositoryImpl(db.userBlockDao(), auth)
        expenses = ExpenseRepositoryImpl(db.expenseDao(), db.shareDao(), blockDao = db.userBlockDao())
        activity =
            ActivityRepositoryImpl(
                db.commentDao(),
                db.receiptDao(),
                db.historyEventDao(),
                auth,
                receiptStorage = null,
                blockDao = db.userBlockDao(),
            )
    }

    @AfterTest
    fun tearDown() = db.close()

    private suspend fun signIn(): UserId {
        db.userDao().upsert(UserEntity(id = "bob", displayName = "Bob Lin", createdAt = 1, updatedAt = 1))
        return auth.signIn("Alex")
    }

    private suspend fun bill(
        by: UserId,
        me: UserId,
        title: String = "Rude name",
    ): Expense {
        val saved =
            expenses.addExpense(
                NewExpense(
                    groupId = gid,
                    title = title,
                    amountSubunits = 2000,
                    currency = "USD",
                    expenseDate = "2026-12-27",
                    payerUserId = bob,
                    splitMode = "EVEN",
                    createdBy = by,
                    shares = listOf(NewShare(bob, 1000), NewShare(me, 1000)),
                ),
            )
        assertTrue(saved is AppResult.Ok)
        return saved.value
    }

    @Test
    fun block_listsThePerson_andUnblockKeepsATombstoneThatReblockRevives() =
        runTest {
            val me = signIn()
            assertTrue(blocks.block(bob) is AppResult.Ok)
            val listed = blocks.observeBlocked().first().single()
            assertEquals(bob to "Bob Lin", listed.userId to listed.displayName)

            blocks.unblock(bob)
            assertTrue(blocks.observeBlocked().first().isEmpty())
            val row = db.userBlockDao().allForSync().single()
            assertEquals("${me.value}__bob", row.id)
            assertNotNull(row.deletedAt)

            blocks.block(bob)
            val revived = db.userBlockDao().allForSync().single()
            assertNull(revived.deletedAt)
            assertTrue(revived.updatedAt > row.updatedAt, "the newest tap must win the sync merge")
        }

    @Test
    fun block_refusesYourselfAndSignedOut() =
        runTest {
            assertTrue(blocks.block(bob) is AppResult.Err)
            val me = signIn()
            assertTrue(blocks.block(me) is AppResult.Err)
            assertTrue(db.userBlockDao().allForSync().isEmpty())
        }

    @Test
    fun block_hidesOnlyTheirBillNames_andLeavesTheMoneyAlone() =
        runTest {
            val me = signIn()
            val theirs = bill(by = bob, me = me)
            val mine = bill(by = me, me = me, title = "Tacos")
            val before = expenses.observeBalances(gid).first()
            blocks.block(bob)

            val shown = expenses.observeExpensesWithShares(gid).first().associate { it.expense.id to it.expense }
            assertEquals(HIDDEN_BILL_NAME, shown.getValue(theirs.id).title)
            assertEquals("Rude name", shown.getValue(theirs.id).realTitle)
            assertEquals("Tacos", shown.getValue(mine.id).title)
            assertEquals(HIDDEN_BILL_NAME, expenses.observeExpense(theirs.id).first()?.expense?.title)
            assertEquals(before, expenses.observeBalances(gid).first())
            assertEquals("Rude name", db.expenseDao().getById(theirs.id.value)?.title)

            blocks.unblock(bob)
            assertEquals("Rude name", expenses.observeExpense(theirs.id).first()?.expense?.title)
        }

    /** The editor opens on a hidden bill: the save must not read as stale, and must keep the real name. */
    @Test
    fun editingAHiddenBill_savesAgainstTheRealOne() =
        runTest {
            val me = signIn()
            val theirs = bill(by = bob, me = me)
            blocks.block(bob)
            val opened = assertNotNull(expenses.observeExpense(theirs.id).first())
            val saved =
                expenses.editExpense(
                    theirs.id,
                    EditExpense(
                        title = opened.expense.realTitle,
                        amountSubunits = 3000,
                        currency = "USD",
                        expenseDate = "2026-12-27",
                        payerUserId = bob,
                        splitMode = "EVEN",
                        shares = listOf(NewShare(bob, 1500), NewShare(me, 1500)),
                        opened = opened,
                    ),
                )
            assertTrue(saved is AppResult.Ok)
            assertEquals("Rude name", db.expenseDao().getById(theirs.id.value)?.title)
        }

    @Test
    fun block_hidesTheirPhotos_andSaysHowMany() =
        runTest {
            val me = signIn()
            val eid = ExpenseId("e1")
            fun photo(
                id: String,
                by: String,
            ) = ReceiptEntity(
                id = id,
                expenseId = "e1",
                groupId = "g1",
                uploadedBy = by,
                storagePath = id,
                mimeType = "image/jpeg",
                sizeBytes = 1,
                createdAt = 1,
                updatedAt = 1,
            )
            db.receiptDao().upsertAll(listOf(photo("r1", "bob"), photo("r2", me.value)))
            blocks.block(bob)
            assertEquals(listOf("r2"), activity.observeReceipts(eid).first().map { it.id.value })
            assertEquals(1, activity.observeHiddenReceiptCount(eid).first())
        }

    /** The names SQL builds itself (People, shares, payments, Recently deleted) go through the same rule. */
    @Test
    fun block_hidesAOneTimeSplitsNameInRecentlyDeleted() =
        runTest {
            val me = signIn()
            db.groupDao().upsertAll(
                listOf("quick", "group").map { kind ->
                    GroupEntity(
                        id = kind,
                        name = "Rude name",
                        inviteToken = kind,
                        kind = kind,
                        createdBy = "bob",
                        createdAt = 1,
                        updatedAt = 1,
                        deletedAt = 5,
                        deletedBy = "bob",
                    )
                },
            )
            db.memberDao().upsertAll(
                listOf("quick", "group").map {
                    MemberEntity("m-$it", it, me.value, status = MemberEntity.STATUS_ACTIVE, joinedAt = 1, createdAt = 1, updatedAt = 1)
                },
            )
            blocks.block(bob)
            val names = db.groupDao().observeDeletedGroupsForUser(me.value, 0).first().associate { it.id to it.name }
            assertEquals(mapOf("quick" to HIDDEN_BILL_NAME, "group" to "Rude name"), names)
        }
}
