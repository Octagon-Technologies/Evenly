package app.splitevenly.ui.screen.group

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.OutstandingItem
import app.splitevenly.domain.balance.Share
import app.splitevenly.domain.balance.buildDirectedBalances
import app.splitevenly.domain.balance.outstandingDebts
import app.splitevenly.domain.group.Member
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** The Balances tab's rows for the Bob/Tom case: one row per direction, each with its own breakdown. */
class BalanceRowsTest {
    private val tom = UserId("tom")
    private val bob = UserId("bob")

    @Test
    fun personInBothSectionsGetsTwoRowsWithDistinctKeys() {
        val debts =
            buildDirectedBalances(
                listOf(
                    Share("e1", "USD", payerUserId = tom, participantUserId = bob, remainingSubunits = 5000),
                    Share("e2", "USD", payerUserId = bob, participantUserId = tom, remainingSubunits = 10000),
                ),
            )
        val items =
            listOf(
                OutstandingItem(
                    ExpenseId("e1"),
                    "Groceries",
                    "2026-06-10",
                    "USD",
                    debtorUserId = bob,
                    creditorUserId = tom,
                    remainingSubunits = 5000,
                ),
                OutstandingItem(
                    ExpenseId("e2"),
                    "Concert",
                    "2026-06-12",
                    "USD",
                    debtorUserId = tom,
                    creditorUserId = bob,
                    remainingSubunits = 10000,
                ),
            )
        val members =
            listOf(
                Member(tom, "Tom", isPlaceholder = false, isAdmin = true, joinedAt = 0),
                Member(bob, "Bob", isPlaceholder = true, isAdmin = false, joinedAt = 0),
            )

        val rows = buildBalances(debts, items, members, tom, today = "2026-06-15")

        val youOwe = rows.single { !it.owedToYou }
        val owesYou = rows.single { it.owedToYou }
        assertEquals("Bob", youOwe.peerName)
        assertEquals("Bob", owesYou.peerName)
        assertEquals(listOf("Concert"), youOwe.lines.map { it.title })
        assertEquals(listOf("Groceries"), owesYou.lines.map { it.title })
        assertNotEquals(youOwe.key, owesYou.key, "expanding one row must not expand the other")
    }

    @Test
    fun debtsAndExpenseBreakdownsKeepNativeCurrencyAndDirection() {
        val items =
            listOf(
                OutstandingItem(ExpenseId("usd"), "Coffee", "2026-06-10", "USD", tom, bob, 2000),
                OutstandingItem(ExpenseId("eur"), "Taxi", "2026-06-10", "EUR", tom, bob, 1000),
                OutstandingItem(ExpenseId("received"), "Dinner", "2026-06-10", "EUR", bob, tom, 500),
            )
        val debts = outstandingDebts(items)
        val rows = buildBalances(debts, items, emptyList(), tom, "2026-06-15")
        assertEquals(3, rows.size)
        assertEquals(2000L, debts.single { it.currency == "USD" }.amountSubunits)
        assertEquals(listOf("Taxi"), rows.single { it.currency == "EUR" && !it.owedToYou }.lines.map { it.title })
        assertEquals(listOf("Dinner"), rows.single { it.currency == "EUR" && it.owedToYou }.lines.map { it.title })
    }
}
