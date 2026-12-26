package app.splitevenly.data.repository

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.ExpenseStatus
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import app.splitevenly.domain.expense.EditExpense
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.expense.NewExpense
import app.splitevenly.domain.expense.NewShare
import app.splitevenly.domain.fx.CurrencyInfo
import app.splitevenly.domain.fx.FxResult
import app.splitevenly.domain.repository.FxRepository
import app.splitevenly.domain.settlement.NewSettlement
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for [ExpenseRepositoryImpl]: the atomic expense+shares write with status recompute
 * (02 §7.5, AC-INV-001/003), the AC-INV-001 sum guard, edit (full share replacement + version bump),
 * and soft delete.
 */
class ExpenseRepositoryTest {
    private lateinit var db: EvenlyDatabase
    private lateinit var repo: ExpenseRepositoryImpl

    @BeforeTest
    fun setUp() {
        db = inMemoryTestDatabase()
        repo = ExpenseRepositoryImpl(db.expenseDao(), db.shareDao(), clockAt("2026-06-12"))
    }

    @AfterTest
    fun tearDown() = db.close()

    private fun newExpense(
        amount: Long = 3000,
        shares: List<NewShare> =
            listOf(
                NewShare(UserId("u1"), 1000),
                NewShare(UserId("u2"), 1000),
                NewShare(UserId("u3"), 1000),
            ),
    ) = NewExpense(
        groupId = GroupId("g1"),
        title = "Dinner",
        amountSubunits = amount,
        currency = "USD",
        expenseDate = "2026-06-01",
        payerUserId = UserId("u1"),
        splitMode = "EVEN",
        createdBy = UserId("u1"),
        shares = shares,
    )

    private suspend fun add(input: NewExpense = newExpense()): Expense {
        val result = repo.addExpense(input)
        assertTrue(result is AppResult.Ok, "addExpense should succeed")
        return result.value
    }

    @Test
    fun addExpense_persistsExpenseAndShares_activeStatus() =
        runTest {
            val expense = add() // payer u1 is also a participant

            val detail = repo.observeExpense(expense.id).first()
            assertNotNull(detail)
            assertEquals(3, detail.shares.size)
            assertEquals(ExpenseStatus.ACTIVE, detail.expense.status)
            // The payer's own share is born resolved; the other two stay unpaid. 2000 still outstanding.
            val byUser = detail.shares.associateBy { it.userId.value }
            assertEquals(0, byUser["u1"]?.remainingSubunits)
            assertTrue(listOf("u2", "u3").all { byUser[it]?.remainingSubunits == byUser[it]?.owedSubunits })
            assertEquals(2000, detail.shares.sumOf { it.remainingSubunits })
            assertEquals(3000, detail.shares.sumOf { it.owedSubunits })

            assertEquals(listOf(expense.id), repo.observeExpenses(GroupId("g1")).first().map { it.id })
        }

    @Test
    fun addExpense_payerIsParticipant_resolvesOnlyPayerShare() =
        runTest {
            // u1 pays and is a participant — a person can't owe themselves, so u1's share starts resolved
            // while u2/u3 start unpaid. Owed amounts are untouched (only remaining is zeroed).
            val expense = add()

            val byUser =
                repo
                    .observeExpense(expense.id)
                    .first()!!
                    .shares
                    .associateBy { it.userId.value }
            assertEquals(0, byUser["u1"]?.remainingSubunits, "payer's own share starts resolved")
            assertEquals(1000, byUser["u1"]?.owedSubunits, "owed is unchanged — only remaining is zeroed")
            assertEquals(1000, byUser["u2"]?.remainingSubunits, "non-payer starts unpaid")
            assertEquals(1000, byUser["u3"]?.remainingSubunits, "non-payer starts unpaid")
        }

    @Test
    fun addExpense_payerCoversWholeExpense_isSettledImmediately() =
        runTest {
            // The payer is the only participant (a solo expense) — nothing is outstanding, so it is SETTLED
            // at creation rather than perpetually ACTIVE on a debt to oneself.
            val expense = add(newExpense(amount = 1000, shares = listOf(NewShare(UserId("u1"), 1000))))

            val detail = repo.observeExpense(expense.id).first()
            assertNotNull(detail)
            // "Settled" is derived, not stored: the payer's own share derives to remaining 0, so every
            // share is paid ⇒ settled. The stored status stays ACTIVE (only deletion is stored).
            assertEquals(0, detail.shares.single().remainingSubunits)
            assertTrue(detail.shares.all { it.remainingSubunits == 0L }, "self-covered expense is settled (derived)")
            assertEquals(ExpenseStatus.ACTIVE, detail.expense.status)
        }

    @Test
    fun editExpense_payerIsParticipant_resolvesPayerShare() =
        runTest {
            val created = add() // status starts with u1 resolved

            val edited =
                repo.editExpense(
                    created.id,
                    EditExpense(
                        title = "Lunch",
                        amountSubunits = 2000,
                        currency = "USD",
                        expenseDate = "2026-06-02",
                        payerUserId = UserId("u2"), // payer changes to u2
                        splitMode = "EVEN",
                        shares = listOf(NewShare(UserId("u1"), 1000), NewShare(UserId("u2"), 1000)),
                    ),
                )
            assertTrue(edited is AppResult.Ok)

            // After the edit the new payer (u2) owns the resolved self-share; u1 is now unpaid.
            val byUser =
                repo
                    .observeExpense(created.id)
                    .first()!!
                    .shares
                    .associateBy { it.userId.value }
            assertEquals(0, byUser["u2"]?.remainingSubunits, "new payer's share is resolved")
            assertEquals(1000, byUser["u1"]?.remainingSubunits, "former payer now owes their share")
        }

    @Test
    fun addExpense_sharesDontSumToAmount_returnsValidation() =
        runTest {
            val result =
                repo.addExpense(
                    newExpense(amount = 3000, shares = listOf(NewShare(UserId("u1"), 1000), NewShare(UserId("u2"), 1000))),
                )
            assertTrue(result is AppResult.Err)
            assertTrue((result.error as AppError.Validation).fieldErrors.containsKey("shares")) // AC-INV-001
        }

    @Test
    fun addExpense_blankTitle_returnsValidation() =
        runTest {
            val result = repo.addExpense(newExpense().copy(title = "  "))
            assertTrue(result is AppResult.Err)
            assertTrue((result.error as AppError.Validation).fieldErrors.containsKey("title"))
        }

    @Test
    fun addExpense_nonPositiveAmount_returnsValidation() =
        runTest {
            val result = repo.addExpense(newExpense(amount = 0, shares = listOf(NewShare(UserId("u1"), 0))))
            assertTrue(result is AppResult.Err)
            assertTrue((result.error as AppError.Validation).fieldErrors.containsKey("amount"))
        }

    @Test
    fun editExpense_replacesSharesAndBumpsVersion() =
        runTest {
            val created = add()
            assertEquals(1, created.rowVersion)

            val edited =
                repo.editExpense(
                    created.id,
                    EditExpense(
                        title = "Lunch",
                        amountSubunits = 2000,
                        currency = "USD",
                        expenseDate = "2026-06-02",
                        payerUserId = UserId("u1"),
                        splitMode = "EVEN",
                        shares = listOf(NewShare(UserId("u1"), 1000), NewShare(UserId("u2"), 1000)),
                    ),
                )
            assertTrue(edited is AppResult.Ok)
            assertEquals("Lunch", edited.value.title)
            assertEquals(2, edited.value.rowVersion)

            val detail = repo.observeExpense(created.id).first()
            assertNotNull(detail)
            assertEquals(2, detail.shares.size)
            assertEquals(2000, detail.expense.amountSubunits)
        }

    @Test
    fun addExpense_preservesRawSplitInputs_forEditReRender() =
        runTest {
            // A PERCENT split: the raw percentages must survive the round-trip so the editor can re-render.
            val created =
                add(
                    newExpense(
                        amount = 3000,
                        shares =
                            listOf(
                                NewShare(UserId("u1"), 1500, sharePercentage = 50.0),
                                NewShare(UserId("u2"), 900, sharePercentage = 30.0),
                                NewShare(UserId("u3"), 600, sharePercentage = 20.0),
                            ),
                    ).copy(splitMode = "PERCENT"),
                )

            val detail = repo.observeExpense(created.id).first()
            assertNotNull(detail)
            val byUser = detail.shares.associateBy { it.userId.value }
            assertEquals(50.0, byUser["u1"]?.sharePercentage)
            assertEquals(30.0, byUser["u2"]?.sharePercentage)
            assertEquals(20.0, byUser["u3"]?.sharePercentage)
            assertTrue(detail.shares.all { it.shareUnits == null && it.shareExactSubunits == null })
        }

    @Test
    fun observeExpensesWithShares_attachesSharesAndExcludesDeleted() =
        runTest {
            val a = add(newExpense(amount = 3000))
            val b =
                add(
                    newExpense(
                        amount = 2000,
                        shares = listOf(NewShare(UserId("u1"), 1000), NewShare(UserId("u2"), 1000)),
                    ).copy(title = "Cab"),
                )
            repo.deleteExpense(b.id)

            val rows = repo.observeExpensesWithShares(GroupId("g1")).first()
            assertEquals(listOf(a.id), rows.map { it.expense.id }, "soft-deleted expense is excluded")
            assertEquals(3, rows.single().shares.size)
            assertEquals(3000, rows.single().shares.sumOf { it.owedSubunits })
        }

    // ── Currency vs. recorded payments (R1) ──────────────────────────────────────────────────────

    private fun settlements() = SettlementRepositoryImpl(db.settlementDao(), db.shareDao(), clockAt("2026-06-12"))

    /** u2 pays u1 their whole $10.00 share of the $30.00 dinner. */
    private suspend fun payOffU2(expense: Expense) {
        val paid =
            settlements().applySettlement(
                NewSettlement(
                    groupId = GroupId("g1"),
                    fromUserId = UserId("u2"),
                    toUserId = UserId("u1"),
                    paymentCurrency = "USD",
                    paymentAmountSubunits = 1000,
                    createdBy = UserId("u2"),
                    expenseId = expense.id,
                ),
            )
        assertTrue(paid is AppResult.Ok, "the payment has to land for the guard to have anything to guard")
    }

    private fun editTo(currency: String) =
        EditExpense(
            title = "Dinner",
            amountSubunits = 3000,
            currency = currency,
            expenseDate = "2026-06-01",
            payerUserId = UserId("u1"),
            splitMode = "EVEN",
            shares = listOf(NewShare(UserId("u1"), 1000), NewShare(UserId("u2"), 1000), NewShare(UserId("u3"), 1000)),
        )

    /**
     * The share id survives an edit on purpose, so allocations stay linked — which is exactly why
     * re-denominating the expense is not a rename. `ShareDao`'s derived remaining subtracts an
     * allocation with no regard to currency, so a $10.00 payment would read as paying off a EUR 10,00
     * debt, `observeOutstandingItems` would drop the line, and `writeSettlement` would not even let u2
     * pay the difference: there would be no outstanding EUR row to allocate against.
     */
    @Test
    fun editExpense_cannotRedenominateAnExpenseSomebodyHasAlreadyPaidAgainst() =
        runTest {
            val created = add()
            payOffU2(created)

            val result = repo.editExpense(created.id, editTo("EUR"))

            assertTrue(result is AppResult.Err)
            assertTrue((result.error as AppError.Validation).fieldErrors.containsKey("currency"))
            assertEquals("USD", db.expenseDao().getById(created.id.value)!!.currency, "and nothing was written")
            assertEquals(1, db.expenseDao().getById(created.id.value)!!.rowVersion, "not even a version bump")
        }

    /** The guard is about the allocations, not about the field: with nobody paid, the currency is free. */
    @Test
    fun editExpense_changesCurrencyFreelyWhileNobodyHasPaid() =
        runTest {
            val created = add()

            assertTrue(repo.editExpense(created.id, editTo("EUR")) is AppResult.Ok)

            assertEquals("EUR", db.expenseDao().getById(created.id.value)!!.currency)
        }

    /** And a voided payment is not a payment: it stops offsetting the debt, so it stops pinning the currency. */
    @Test
    fun editExpense_changesCurrencyOnceThePaymentHasBeenVoided() =
        runTest {
            val created = add()
            payOffU2(created)
            val settlement = db.settlementDao().allForSync().single()
            assertTrue(settlements().voidSettlement(SettlementId(settlement.id)) is AppResult.Ok)

            assertTrue(repo.editExpense(created.id, editTo("EUR")) is AppResult.Ok)
        }

    @Test
    fun paidExpenseKeepsTheRecipientAndAllocations() = runTest {
        val created = add()
        payOffU2(created)
        val payment = db.settlementDao().allForSync().single()
        val before = db.settlementDao().allocationsForSettlement(payment.id)
        val result = repo.editExpense(created.id, editTo("USD").copy(payerUserId = UserId("u3")))
        assertTrue(result is AppResult.Err)
        assertEquals(created.payerUserId?.value, db.expenseDao().getById(created.id.value)!!.payerUserId)
        assertEquals(before, db.settlementDao().allocationsForSettlement(payment.id))
    }

    private fun withPayments() =
        ExpenseRepositoryImpl(
            db.expenseDao(),
            db.shareDao(),
            clockAt("2026-06-13"),
            historyEventDao = db.historyEventDao(),
            settlementDao = db.settlementDao(),
        )

    @Test
    fun agreedPaymentsGoWithThePayerChangeAndBothAreLogged() = runTest {
        val created = add()
        payOffU2(created)
        val blocking = settlements().blockingPayments(created.id).single()
        assertEquals(1000L, blocking.amountSubunits)
        assertEquals(UserId("u2") to UserId("u1"), blocking.from to blocking.to)
        assertTrue(blocking.alsoFor.isEmpty())

        val edit = editTo("USD").copy(payerUserId = UserId("u3"), removePayments = blocking.ids, editedBy = UserId("u3"))
        assertTrue(withPayments().editExpense(created.id, edit) is AppResult.Ok)

        assertEquals("u3", db.expenseDao().getById(created.id.value)!!.payerUserId)
        assertTrue(db.settlementDao().allForSync().single().deletedAt != null)
        assertTrue(settlements().blockingPayments(created.id).isEmpty())
        val u2 = repo.observeExpense(created.id).first()!!.shares.single { it.userId == UserId("u2") }
        assertEquals(1000L, u2.remainingSubunits)
        val log = db.historyEventDao().allForSync().mapNotNull { it.detail }.toSet()
        assertTrue("payer:u3" in log, "$log")
        assertTrue(log.any { it.startsWith("removed:1000:u2:payer:${created.id.value}:") }, "$log")
    }

    /** The list on screen can be out of date by the time it is agreed to. */
    @Test
    fun aPaymentTheEditorNeverSawKeepsEveryPaymentAndThePayer() = runTest {
        val created = add()
        payOffU2(created)
        val stale = editTo("USD").copy(payerUserId = UserId("u3"), removePayments = setOf(SettlementId("another")))
        val result = withPayments().editExpense(created.id, stale)
        assertTrue((result as AppResult.Err).error.let { it as AppError.Validation }.fieldErrors.containsKey("payer"))
        assertEquals("u1", db.expenseDao().getById(created.id.value)!!.payerUserId)
        assertEquals(null, db.settlementDao().allForSync().single().deletedAt)
        assertTrue(db.historyEventDao().allForSync().none { it.type == "SETTLEMENT_REMOVED" })
    }

    @Test
    fun agreedPaymentsStayWhenThePayerDoesNotChange() = runTest {
        val created = add()
        payOffU2(created)
        val ids = settlements().blockingPayments(created.id).single().ids
        assertTrue(withPayments().editExpense(created.id, editTo("USD").copy(title = "Lunch", removePayments = ids)) is AppResult.Ok)
        assertEquals(null, db.settlementDao().allForSync().single().deletedAt)
    }

    /** Metadata stays editable after a payment. */
    @Test
    fun editExpense_withAPaymentApplied_stillAcceptsMetadataChanges() =
        runTest {
            val created = add()
            payOffU2(created)

            val result = repo.editExpense(created.id, editTo("USD").copy(title = "Dinner at Nopa", notes = "split 3 ways"))

            assertTrue(result is AppResult.Ok)
            assertEquals("Dinner at Nopa", db.expenseDao().getById(created.id.value)!!.title)
        }

    // ── Converted balances round once per figure, not once per share (R14) ───────────────────────

    /** A fixed rate, so the test is about *where* the rounding happens and nothing else. */
    private class FixedRateFx(
        private val rate: Double,
    ) : FxRepository {
        override suspend fun rate(
            from: String,
            to: String,
            asOf: String,
        ): FxResult = if (from == to) FxResult.Same else FxResult.Live(rate, asOfDate = asOf, stale = false)

        override suspend fun refreshIfStale(): AppResult<Unit> = AppResult.Ok(Unit)

        override suspend fun currencies(): List<CurrencyInfo> = emptyList()
    }

    /**
     * Fifteen EUR shares of 333 subunits, at a rate that lands each one on a half-subunit.
     *
     * Converting share by share rounds fifteen times and sums the roundings: 15 × 500 = 7500. Netting the
     * pair in its own currency first and converting once gives 7493. Nothing is stored either way, but the
     * balance on screen has to be the number a person gets when they add the expenses up themselves.
     */
    @Test
    fun observeBalances_convertsTheNettedFigureRatherThanEachShare() =
        runTest {
            db.groupDao().upsert(
                GroupEntity(
                    id = "g1",
                    name = "Trip",
                    baseCurrency = "USD",
                    adminUserId = "u1",
                    inviteToken = "t1",
                    createdAt = 1,
                    createdBy = "u1",
                    updatedAt = 1,
                ),
            )
            val converting =
                ExpenseRepositoryImpl(
                    db.expenseDao(),
                    db.shareDao(),
                    clockAt("2026-06-12"),
                    fxRepository = FixedRateFx(1.5),
                    groupDao = db.groupDao(),
                )
            repeat(15) { i ->
                add(
                    newExpense(amount = 333, shares = listOf(NewShare(UserId("u2"), 333)))
                        .copy(currency = "EUR", title = "Coffee $i"),
                )
            }

            val debts = converting.observeBalances(GroupId("g1")).first()

            assertEquals(1, debts.size)
            assertEquals("USD", debts.single().currency)
            assertEquals(7493L, debts.single().amountSubunits, "not 7500, which is fifteen roundings summed")
        }

    /** A currency with no rate is still its own row, so nothing is dropped or mis-netted. */
    @Test
    fun observeBalances_leavesAPairWithNoRateInItsOwnCurrency() =
        runTest {
            db.groupDao().upsert(
                GroupEntity(
                    id = "g1",
                    name = "Trip",
                    baseCurrency = "USD",
                    adminUserId = "u1",
                    inviteToken = "t1",
                    createdAt = 1,
                    createdBy = "u1",
                    updatedAt = 1,
                ),
            )
            val noRates =
                object : FxRepository {
                    override suspend fun rate(
                        from: String,
                        to: String,
                        asOf: String,
                    ): FxResult = if (from == to) FxResult.Same else FxResult.Unavailable

                    override suspend fun refreshIfStale(): AppResult<Unit> = AppResult.Ok(Unit)

                    override suspend fun currencies(): List<CurrencyInfo> = emptyList()
                }
            val converting =
                ExpenseRepositoryImpl(
                    db.expenseDao(),
                    db.shareDao(),
                    clockAt("2026-06-12"),
                    fxRepository = noRates,
                    groupDao = db.groupDao(),
                )
            add(newExpense(amount = 1000, shares = listOf(NewShare(UserId("u2"), 1000))).copy(currency = "JPY"))

            val debts = converting.observeBalances(GroupId("g1")).first()

            assertEquals("JPY", debts.single().currency)
            assertEquals(1000L, debts.single().amountSubunits)
        }

    @Test
    fun deleteExpense_softDeletes() =
        runTest {
            val created = add()
            assertTrue(repo.deleteExpense(created.id) is AppResult.Ok)

            assertNull(repo.observeExpense(created.id).first())
            assertTrue(repo.observeExpenses(GroupId("g1")).first().isEmpty())
            assertEquals(ExpenseStatus.DELETED, db.expenseDao().getById(created.id.value)?.status)
        }

    /** A page open on a bill must tell "deleted" from "not synced yet"; both read as a null expense. */
    @Test
    fun observeExpenseDeleted_isTrueOnlyForADeletedExpense() =
        runTest {
            val created = add()
            assertFalse(repo.observeExpenseDeleted(created.id).first())
            assertFalse(repo.observeExpenseDeleted(ExpenseId("not-synced-yet")).first())

            repo.deleteExpense(created.id)
            assertTrue(repo.observeExpenseDeleted(created.id).first())
        }
}
