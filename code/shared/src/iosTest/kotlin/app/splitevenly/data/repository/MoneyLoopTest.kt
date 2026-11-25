package app.splitevenly.data.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import app.splitevenly.domain.expense.NewExpense
import app.splitevenly.domain.expense.NewShare
import app.splitevenly.domain.group.NewGroup
import app.splitevenly.domain.settlement.NewSettlement
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * End-to-end of the wired money loop over the real repos + in-memory DB:
 * add a placeholder, split an expense paid by them, see the bilateral debt, then settle it and watch
 * the balance clear. Backs the UI wiring (addPlaceholder / observeBalances / applySettlement).
 */
class MoneyLoopTest {

    private lateinit var db: EvenlyDatabase
    private lateinit var groups: GroupRepositoryImpl
    private lateinit var expenses: ExpenseRepositoryImpl
    private lateinit var settlements: SettlementRepositoryImpl

    @BeforeTest
    fun setUp() {
        db = inMemoryTestDatabase()
        val clock = clockAt("2026-06-15")
        groups = GroupRepositoryImpl(db.groupDao(), db.memberDao(), db.userDao(), db.expenseDao(), db.placeholderMergeDao(), db.placeholderClaimAnswerDao(), clock)
        expenses = ExpenseRepositoryImpl(db.expenseDao(), db.shareDao(), clock)
        settlements = SettlementRepositoryImpl(db.settlementDao(), db.shareDao(), clock)
    }

    @AfterTest
    fun tearDown() = db.close()

    @Test
    fun placeholder_expense_creates_balance_then_settlement_clears_it() = runTest {
        val me = UserId("11111111-1111-1111-1111-111111111111")
        db.userDao().upsert(UserEntity(id = me.value, displayName = "Me", createdAt = 0, updatedAt = 0))

        val group = (groups.createGroup(NewGroup("Trip", "USD", me, "🏝️")) as AppResult.Ok).value
        val bob = (groups.addPlaceholder(group.id, "Bob") as AppResult.Ok).value.userId

        // Bob fronts $60; split evenly between me + Bob → I owe Bob $30.
        expenses.addExpense(
            NewExpense(
                groupId = group.id,
                title = "Cabana",
                amountSubunits = 6000,
                currency = "USD",
                expenseDate = "2026-06-15",
                payerUserId = bob,
                splitMode = "EVEN",
                createdBy = me,
                shares = listOf(NewShare(me, 3000), NewShare(bob, 3000)),
            ),
        )

        val debts = expenses.observeBalances(group.id).first()
        assertEquals(1, debts.size, "exactly one debt (Bob's own share is never a debt)")
        assertEquals(me, debts[0].debtorUserId)
        assertEquals(bob, debts[0].creditorUserId)
        assertEquals(3000, debts[0].amountSubunits)

        settlements.applySettlement(
            NewSettlement(group.id, fromUserId = me, toUserId = bob, paymentCurrency = "USD", paymentAmountSubunits = 3000, createdBy = me),
        )

        assertTrue(expenses.observeBalances(group.id).first().isEmpty(), "settling the full amount clears the balance")
    }

    /**
     * The Nov 2026 tester case: Bob owes Tom $50 and Tom owes Bob $100. Balances must show both
     * directions, and each must equal what its settle screen asks for (the outstanding lines in that
     * direction, which `SettlePersonRoute` lists). Recording "Bob paid you" clears only Bob's direction.
     */
    @Test
    fun opposing_debts_show_both_directions_and_each_matches_its_settle_amount() = runTest {
        val tom = UserId("22222222-2222-2222-2222-222222222222")
        db.userDao().upsert(UserEntity(id = tom.value, displayName = "Tom", createdAt = 0, updatedAt = 0))
        val group = (groups.createGroup(NewGroup("Flat", "USD", tom, "🏠")) as AppResult.Ok).value
        val bob = (groups.addPlaceholder(group.id, "Bob") as AppResult.Ok).value.userId

        // Tom paid $100, split evenly: Bob owes Tom $50.
        expenses.addExpense(
            NewExpense(
                groupId = group.id, title = "Groceries", amountSubunits = 10000, currency = "USD", expenseDate = "2026-06-10",
                payerUserId = tom, splitMode = "EVEN", createdBy = tom, shares = listOf(NewShare(tom, 5000), NewShare(bob, 5000)),
            ),
        )
        // Bob paid $200, split evenly: Tom owes Bob $100.
        expenses.addExpense(
            NewExpense(
                groupId = group.id, title = "Concert", amountSubunits = 20000, currency = "USD", expenseDate = "2026-06-12",
                payerUserId = bob, splitMode = "EVEN", createdBy = tom, shares = listOf(NewShare(tom, 10000), NewShare(bob, 10000)),
            ),
        )

        val debts = expenses.observeBalances(group.id).first()
        assertEquals(2, debts.size, "both directions, never one net row")
        val bobOwesTom = debts.single { it.debtorUserId == bob && it.creditorUserId == tom }
        val tomOwesBob = debts.single { it.debtorUserId == tom && it.creditorUserId == bob }
        assertEquals(5000, bobOwesTom.amountSubunits)
        assertEquals(10000, tomOwesBob.amountSubunits)

        // What each settle side would ask for: the outstanding lines in that one direction.
        val items = expenses.observeOutstandingItems(group.id).first()
        val settleTomPays = items.filter { it.debtorUserId == tom && it.creditorUserId == bob }
        val settleBobPaid = items.filter { it.debtorUserId == bob && it.creditorUserId == tom }
        assertEquals(tomOwesBob.amountSubunits, settleTomPays.sumOf { it.remainingSubunits }, "Tom's Balances row == his Settle amount")
        assertEquals(bobOwesTom.amountSubunits, settleBobPaid.sumOf { it.remainingSubunits }, "Bob's Balances row == Tom's 'Bob paid you' amount")

        // Tom records "Bob paid you" for what Bob owes: a payment FROM Bob TO Tom.
        val received =
            settlements.applySettlement(
                NewSettlement(
                    group.id, fromUserId = bob, toUserId = tom, paymentCurrency = "USD", paymentAmountSubunits = 5000, createdBy = tom,
                    expenseIds = settleBobPaid.map { it.expenseId },
                ),
            )
        assertTrue(received is AppResult.Ok, "recording the received direction succeeds")

        val after = expenses.observeBalances(group.id).first()
        assertEquals(listOf(Triple(tom, bob, 10000L)), after.map { Triple(it.debtorUserId, it.creditorUserId, it.amountSubunits) })

        settlements.applySettlement(
            NewSettlement(group.id, fromUserId = tom, toUserId = bob, paymentCurrency = "USD", paymentAmountSubunits = 10000, createdBy = tom),
        )
        assertTrue(expenses.observeBalances(group.id).first().isEmpty(), "both directions settled")
    }
}
