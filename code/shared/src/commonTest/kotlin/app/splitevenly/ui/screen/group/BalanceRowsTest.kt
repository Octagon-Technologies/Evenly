package app.splitevenly.ui.screen.group

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Share
import app.splitevenly.domain.balance.buildDirectedBalances
import app.splitevenly.domain.balance.netByPair
import app.splitevenly.domain.people.PeopleLine
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.RosterEntry
import app.splitevenly.domain.people.buildPeople
import app.splitevenly.ui.screen.home.HomeBalance
import app.splitevenly.ui.screen.home.homeBalances
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Balances tab (People fixed to one group) and the group's Home card say the same number (N3). */
class BalanceRowsTest {
    private val me = UserId("me")

    private fun line(
        debtor: String,
        creditor: String,
        amount: Long,
        currency: String = "USD",
    ) = PeopleLine(
        "lisbon",
        "Lisbon",
        "💸",
        false,
        "$debtor-$creditor-$currency",
        "Dinner",
        "2026-06-10",
        currency,
        debtor,
        creditor,
        amount,
    )

    private val roster =
        listOf("me", "cyn", "dan").map { RosterEntry("lisbon", "Lisbon", "💸", it, it, isPlaceholder = false) }

    private fun tab(lines: List<PeopleLine>) = buildPeople("me", lines, roster, emptyList(), scope = PeopleScope.Group("lisbon"))

    private fun homeCard(lines: List<PeopleLine>) =
        homeBalances(
            netByPair(
                buildDirectedBalances(
                    lines.map { Share(it.expenseId, it.currency, UserId(it.creditorUserId), UserId(it.debtorUserId), it.remainingSubunits) },
                ),
            ),
            me,
        )

    @Test
    fun aPairWithMoneyBothWaysIsOneRowAtTheDifference() {
        val lines = listOf(line("me", "cyn", 10000), line("cyn", "me", 5000))
        assertEquals(mapOf("USD" to 5000L), tab(lines).youOwe.single().netYouOweTotals)
        assertTrue(tab(lines).owing.isEmpty())
        assertEquals(listOf(HomeBalance(owedToViewer = false, currency = "USD", subunits = 5000)), homeCard(lines))
    }

    @Test
    fun differentPeopleDoNotNetAgainstEachOther() {
        val lines = listOf(line("me", "cyn", 10000), line("dan", "me", 4000))
        assertEquals(
            listOf(HomeBalance(false, "USD", 10000), HomeBalance(true, "USD", 4000)),
            homeCard(lines),
        )
        assertEquals(mapOf("USD" to 10000L), tab(lines).youOweTotals)
        assertEquals(mapOf("USD" to 4000L), tab(lines).totals)
    }

    @Test
    fun currenciesKeepTheirOwnRows() {
        val lines = listOf(line("me", "cyn", 2000), line("cyn", "me", 1000, currency = "EUR"))
        assertEquals(listOf(HomeBalance(false, "USD", 2000), HomeBalance(true, "EUR", 1000)), homeCard(lines))
        assertEquals(mapOf("USD" to 2000L), tab(lines).youOweTotals)
        assertEquals(mapOf("EUR" to 1000L), tab(lines).totals)
    }
}
