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

/** `docs/features/overpayments.md` through the real Room schema. Andrew is the viewer; Cynthia paid the bills. */
class ExtraMoneyRepositoryTest {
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
        payer: UserId = cynthia,
        debtor: UserId = andrew,
    ): Expense {
        val r =
            expenses.addExpense(
                NewExpense(
                    groupId = lisbon,
                    title = title,
                    amountSubunits = amount,
                    currency = "USD",
                    expenseDate = date,
                    payerUserId = payer,
                    splitMode = "EXACT",
                    createdBy = payer,
                    shares = listOf(NewShare(debtor, amount)),
                ),
            )
        assertTrue(r is AppResult.Ok)
        return r.value
    }

    private suspend fun pay(
        amount: Long,
        extra: Long,
        from: UserId = andrew,
        to: UserId = cynthia,
    ) = settlements.applySettlement(
        NewSettlement(
            groupId = lisbon,
            fromUserId = from,
            toUserId = to,
            paymentCurrency = "USD",
            paymentAmountSubunits = amount,
            createdBy = from,
            extraSubunits = extra,
        ),
    )

    /** Positive: Cynthia owes Andrew. */
    private suspend fun net(): Long {
        val balances = expenses.observeBalances(lisbon).first()
        return balances.sumOf { if (it.creditorUserId == andrew) it.amountSubunits else -it.amountSubunits }
    }

    private suspend fun left(expense: Expense) =
        expenses
            .observeExpense(expense.id)
            .first()!!
            .shares
            .single()
            .remainingSubunits

    private suspend fun person(): Person =
        people
            .observePeople(andrew)
            .first()
            .everyone
            .single { it.key == "cynthia" }

    @Test
    fun aHundredOnATwentyDollarDebtLeavesEightyOwedBackEverywhere() =
        runTest {
            val groceries = bill("Groceries", "2026-12-10", 2000)
            assertTrue(pay(10000, extra = 8000) is AppResult.Ok)

            assertEquals(0, left(groceries))
            assertEquals(8000, net())
            assertEquals(mapOf("USD" to 8000L), person().netTotals)
            assertEquals(8000, person().extras.single().leftSubunits)
            assertTrue(person().extras.single().fromViewer)
        }

    @Test
    fun payingBackOnlyTheExtraLeavesTheOpenExpenseOpen() =
        runTest {
            val bowling = bill("Bowling", "2026-12-05", 106)
            assertTrue(pay(788, extra = 788, from = cynthia, to = andrew) is AppResult.Ok)
            assertEquals(mapOf("USD" to 894L), person().netYouOweTotals)

            val lines =
                person().youOweExpenses.map {
                    NetLine(
                        it.groupId,
                        it.expenseId,
                        it.expenseDate,
                        it.youOwe,
                        it.amountSubunits,
                        it.isExtra,
                    )
                }
            val extra = NetPayment(lines.filter { it.isExtra })
            assertTrue(people.recordPayment(andrew, person(), "USD", extra.legs(mapOf("lisbon" to 788L))) is AppResult.Ok)

            assertEquals(106, left(bowling))
            assertEquals(mapOf("USD" to 106L), person().netYouOweTotals)
            assertTrue(person().extras.isEmpty())
        }

    @Test
    fun withoutSayingSoPayingMoreThanOwedIsRefused() =
        runTest {
            bill("Groceries", "2026-12-10", 2000)
            assertTrue(pay(10000, extra = 0) is AppResult.Err)
            assertTrue(pay(10000, extra = 7000) is AppResult.Err)
            assertEquals(-2000, net())
        }

    @Test
    fun oneBillNeverTakesExtra() =
        runTest {
            val groceries = bill("Groceries", "2026-12-10", 2000)
            val r =
                settlements.applySettlement(
                    NewSettlement(lisbon, andrew, cynthia, "USD", 2500, andrew, expenseId = groceries.id, extraSubunits = 500),
                )
            assertTrue(r is AppResult.Err)
        }

    @Test
    fun theNextBillIsPaidByItself_andDeletingItGivesTheMoneyBack() =
        runTest {
            bill("Groceries", "2026-12-10", 2000)
            pay(10000, extra = 8000)
            val train = bill("Train tickets", "2026-12-18", 6000)

            assertEquals(0, left(train))
            assertEquals(
                6000,
                expenses
                    .observeExpense(train.id)
                    .first()!!
                    .shares
                    .single()
                    .coveredSubunits,
            )
            assertEquals(2000, net())
            assertEquals(
                "Train tickets",
                person()
                    .extras
                    .single()
                    .usedOn
                    .single()
                    .title,
            )
            assertEquals(8000, person().extras.single().paidSubunits)

            expenses.deleteExpense(train.id)
            assertEquals(8000, net())
        }

    @Test
    fun deletingABillPaidDirectlyCancelsOnlyWhatWasPaidOnIt() =
        runTest {
            val groceries = bill("Groceries", "2026-12-10", 2000)
            pay(10000, extra = 8000)
            expenses.deleteExpense(groceries.id)
            assertEquals(8000, net())
            assertEquals(8000, person().netTotals["USD"])
        }

    @Test
    fun aBillTheExtraOnlyPartlyCoversCanBePaidForTheRestAndNoMore() =
        runTest {
            bill("Groceries", "2026-12-10", 2000)
            pay(10000, extra = 8000)
            val hotel = bill("Hotel", "2026-12-18", 10000)
            assertEquals(2000, left(hotel))
            assertTrue(pay(2001, extra = 0) is AppResult.Err)
            assertTrue(pay(2000, extra = 0) is AppResult.Ok)
            assertEquals(0, net())
        }

    @Test
    fun cynthiaCanPayItBackFromPeople() =
        runTest {
            bill("Groceries", "2026-12-10", 2000)
            pay(10000, extra = 8000)
            val r = people.recordPayment(andrew, person(), "USD", listOf(NetLeg("lisbon", false, 8000, emptyList(), 8000)))
            assertTrue(r is AppResult.Ok)
            assertEquals(0, net())
            assertTrue(person().extras.isEmpty())
        }

    @Test
    fun payingAheadWhenEvenUsesTheGroupLastShared() =
        runTest {
            bill("Groceries", "2026-12-10", 2000)
            pay(2000, extra = 0)
            val person = person()
            assertTrue(!person.owesYou && !person.youOweThem)
            assertEquals("lisbon", person.extraHome?.groupId)
            assertTrue(
                people.recordPayment(andrew, person, "USD", listOf(NetLeg("lisbon", true, 10000, emptyList(), 10000))) is AppResult.Ok,
            )
            assertEquals(10000, net())
        }

    @Test
    fun aShareLoweredAfterPayingJoinsTheBalance_andThePaymentCanStillBeEdited() =
        runTest {
            val dinner = bill("Dinner", "2026-12-10", 2000)
            val paid = pay(2000, extra = 0)
            assertTrue(paid is AppResult.Ok)
            val edited =
                expenses.editExpense(
                    dinner.id,
                    EditExpense(
                        title = "Dinner",
                        amountSubunits = 1500,
                        currency = "USD",
                        expenseDate = "2026-12-10",
                        payerUserId = cynthia,
                        splitMode = "EXACT",
                        editedBy = cynthia,
                        shares = listOf(NewShare(andrew, 1500)),
                    ),
                )
            assertTrue(edited is AppResult.Ok)
            assertEquals(0, left(dinner))
            assertEquals(500, net())
            val over = expenses.observeOverpayments(lisbon, andrew).first().single()
            assertEquals(500, over.loweredSubunits)

            assertTrue(settlements.editSettlement(paid.value.id, 1800, actor = andrew) is AppResult.Ok)
            assertEquals(300, net())
        }

    @Test
    fun removingThePaymentRemovesItsExtra() =
        runTest {
            bill("Groceries", "2026-12-10", 2000)
            val paid = pay(10000, extra = 8000)
            assertTrue(paid is AppResult.Ok)
            settlements.voidSettlement(paid.value.id, andrew)
            assertEquals(-2000, net())
            assertNull(person().extras.singleOrNull())
        }
}
