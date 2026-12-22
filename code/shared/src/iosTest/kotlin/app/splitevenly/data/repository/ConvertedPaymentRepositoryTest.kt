package app.splitevenly.data.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import app.splitevenly.domain.expense.EditExpense
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.expense.NewExpense
import app.splitevenly.domain.expense.NewShare
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.settlement.NetLeg
import app.splitevenly.domain.settlement.NetLine
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.domain.settlement.NewSettlement
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A payment in one currency paying shares in another, through the real Room schema. Cynthia paid the bills. */
class ConvertedPaymentRepositoryTest {
    private lateinit var db: EvenlyDatabase
    private lateinit var expenses: ExpenseRepositoryImpl
    private lateinit var settlements: SettlementRepositoryImpl
    private lateinit var people: PeopleRepositoryImpl

    private val andrew = UserId("andrew")
    private val cynthia = UserId("cynthia")
    private val lisbon = GroupId("lisbon")

    @BeforeTest
    fun setUp() =
        runTest {
            db = inMemoryTestDatabase()
            val clock = clockAt("2026-12-15")
            expenses = ExpenseRepositoryImpl(db.expenseDao(), db.shareDao(), clock, settlementDao = db.settlementDao())
            settlements = SettlementRepositoryImpl(db.settlementDao(), db.shareDao(), clock)
            people = PeopleRepositoryImpl(db.peopleDao(), db.personLinkDao(), settlements, db, clock)
            db.groupDao().upsert(
                GroupEntity(id = "lisbon", name = "Lisbon", inviteToken = "t", createdAt = 1, createdBy = "andrew", updatedAt = 1),
            )
            for (id in listOf("andrew", "cynthia")) {
                db.userDao().upsert(UserEntity(id = id, displayName = id, createdAt = 1, updatedAt = 1))
                db.memberDao().upsert(
                    MemberEntity(id = "m-$id", groupId = "lisbon", userId = id, joinedAt = 1, createdAt = 1, updatedAt = 1),
                )
            }
        }

    @AfterTest
    fun tearDown() = db.close()

    private suspend fun bill(
        title: String,
        date: String,
        amount: Long,
        currency: String,
    ): Expense {
        val r =
            expenses.addExpense(
                NewExpense(
                    groupId = lisbon,
                    title = title,
                    amountSubunits = amount,
                    currency = currency,
                    expenseDate = date,
                    payerUserId = cynthia,
                    splitMode = "EXACT",
                    createdBy = cynthia,
                    shares = listOf(NewShare(andrew, amount)),
                ),
            )
        assertTrue(r is AppResult.Ok)
        return r.value
    }

    private fun usd(
        amount: Long,
        extra: Long = 0,
    ) = NewSettlement(
        groupId = lisbon,
        fromUserId = andrew,
        toUserId = cynthia,
        paymentCurrency = "USD",
        paymentAmountSubunits = amount,
        createdBy = andrew,
        extraSubunits = extra,
        ratesToPayment = mapOf("KES" to 0.0077),
        rateDate = "2026-12-22",
    )

    private suspend fun left(expense: Expense) =
        expenses.observeExpense(expense.id).first()!!.shares.single().remainingSubunits

    @Test
    fun oneDollarPaymentClearsTheDollarAndShillingBills() =
        runTest {
            val airbnb = bill("Airbnb", "2026-12-10", 150_026, "USD")
            val loan = bill("Loan", "2026-12-11", 2_000_000, "KES")
            val paid = settlements.applySettlement(usd(150_026 + 15_400))
            assertTrue(paid is AppResult.Ok)
            assertEquals(0, left(airbnb))
            assertEquals(0, left(loan))
            val allocations = db.settlementDao().allocationsForSettlement(paid.value.id.value).associateBy { it.appliedCurrency }
            assertEquals(2_000_000, allocations.getValue("KES").appliedAmountSubunits)
            assertEquals(0.0077, allocations.getValue("KES").fxRateUsed)
            assertEquals("2026-12-22", allocations.getValue("KES").fxRateDate)
            assertNull(allocations.getValue("USD").fxRateUsed)
        }

    @Test
    fun partPaymentGoesOldestFirstAcrossCurrencies() =
        runTest {
            val loan = bill("Loan", "2026-12-01", 2_000_000, "KES")
            val airbnb = bill("Airbnb", "2026-12-10", 150_026, "USD")
            assertTrue(settlements.applySettlement(usd(10_000)) is AppResult.Ok)
            assertEquals(2_000_000 - 1_298_701, left(loan))
            assertEquals(150_026, left(airbnb))
        }

    @Test
    fun convertedPaymentRefusesExtraMoney() =
        runTest {
            bill("Loan", "2026-12-01", 2_000_000, "KES")
            assertTrue(settlements.applySettlement(usd(15_500, extra = 100)) is AppResult.Err)
        }

    @Test
    fun withoutARateTheOtherCurrencyIsNotPayable() =
        runTest {
            bill("Loan", "2026-12-01", 2_000_000, "KES")
            assertTrue(settlements.applySettlement(usd(15_400).copy(ratesToPayment = emptyMap())) is AppResult.Err)
        }
}
