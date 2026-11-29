package app.splitevenly.domain.people

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Share
import app.splitevenly.domain.balance.buildDirectedBalances
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "You owe", the group filter, and "All settled" (unified balances, slice 2). */
class PeopleDirectionsTest {
    private val me = "me"

    private fun line(
        group: String,
        debtor: String,
        creditor: String,
        amount: Long,
        date: Int = 1,
        currency: String = "USD",
        quick: Boolean = false,
        expense: String = "$group-$debtor-$creditor-$date-$currency",
    ) = PeopleLine(
        group,
        group.replaceFirstChar { it.uppercase() },
        "💸",
        quick,
        expense,
        expense,
        "2026-01-" + date.toString().padStart(2, '0'),
        currency,
        debtor,
        creditor,
        amount,
    )

    private fun member(
        group: String,
        id: String,
        name: String,
        placeholder: Boolean = false,
    ) = RosterEntry(group, group.replaceFirstChar { it.uppercase() }, "💸", id, name, placeholder)

    private fun roster(vararg entries: RosterEntry) =
        entries.toList() + entries.map { it.groupId }.distinct().map { member(it, me, "Me") }

    private val purityEverywhere =
        roster(member("nyc", "p", "Purity"), member("dc", "p", "Purity"), member("nj", "p", "Purity"))

    @Test
    fun aPersonYouOweInOneGroupAndWhoOwesYouInAnotherIsInBothSections() {
        val lines = listOf(line("nyc", "p", me, 10000), line("dc", me, "p", 3000))
        val people = buildPeople(me, lines, purityEverywhere, emptyList())

        val owing = people.owing.single()
        assertEquals(listOf("nyc" to 10000L), owing.groups.map { it.groupId to it.amountSubunits })
        val youOwe = people.youOwe.single()
        assertEquals(listOf("dc" to 3000L), youOwe.youOweGroups.map { it.groupId to it.amountSubunits })
        assertEquals(mapOf("USD" to 10000L), people.totals)
        assertEquals(mapOf("USD" to 3000L), people.youOweTotals)
        assertTrue(people.settled.isEmpty())
    }

    @Test
    fun bothDirectionsInsideOneGroupAreNeverNetted() {
        val lines = listOf(line("nyc", "p", me, 5000), line("nyc", me, "p", 10000))
        val people = buildPeople(me, lines, purityEverywhere, emptyList())
        assertEquals(mapOf("USD" to 5000L), people.owing.single().totals)
        assertEquals(mapOf("USD" to 10000L), people.youOwe.single().youOweTotals)
    }

    @Test
    fun youOweIsPerCurrencyAndCarriesItsExpensesOldestDateAndSortOrder() {
        val lines =
            listOf(
                line("nyc", me, "p", 1000, date = 9),
                line("nyc", me, "p", 500, date = 3),
                line("nj", me, "p", 4000, date = 5, currency = "KES"),
                line("dc", me, "p", 0, date = 2),
            )
        val purity = buildPeople(me, lines, purityEverywhere, emptyList()).youOwe.single()
        assertEquals(mapOf("USD" to 1500L, "KES" to 4000L), purity.youOweTotals)
        assertEquals("2026-01-03", purity.youOweGroups.single { it.groupId == "nyc" }.oldestDate)
        // A paid-back line is not something you owe.
        assertEquals(listOf("2026-01-09", "2026-01-05", "2026-01-03"), purity.youOweExpenses.map { it.expenseDate })
        assertTrue(purity.groups.isEmpty())
    }

    @Test
    fun youOweAmountsSplitOldestFirstLikeOweYouAmounts() {
        val lines = listOf(line("nyc", me, "p", 4500, date = 6), line("nj", me, "p", 1500, date = 2))
        val purity = buildPeople(me, lines, purityEverywhere, emptyList()).youOwe.single()
        val targets = purity.youOweGroups.map { SplitTarget(it.groupId, it.amountSubunits, it.oldestDate) }
        assertEquals(mapOf("nj" to 1500L, "nyc" to 2500L), oldestFirst(4000, targets))
    }

    @Test
    fun aGroupFilterShowsExactlyThatGroupsPairwiseBalances() {
        val roster =
            roster(member("nyc", "p", "Purity"), member("nyc", "k", "Kip"), member("dc", "p", "Purity"))
        val lines =
            listOf(
                line("nyc", "p", me, 4000, date = 1),
                line("nyc", "p", me, 2500, date = 2),
                line("nyc", me, "p", 700, date = 3),
                line("nyc", me, "k", 1200, date = 4),
                line("nyc", "k", me, 300, date = 5),
                line("dc", "p", me, 9999, date = 6),
                line("dc", me, "p", 111, date = 7),
            )
        val scoped = buildPeople(me, lines, roster, emptyList(), scope = PeopleScope.Group("nyc"))

        val pairwise =
            buildDirectedBalances(
                lines.filter { it.groupId == "nyc" }.map {
                    Share(it.expenseId, it.currency, UserId(it.creditorUserId), UserId(it.debtorUserId), it.remainingSubunits)
                },
            ).associate { (it.debtorUserId.value to it.creditorUserId.value) to it.amountSubunits }

        val owedToMe = scoped.owing.associate { it.key to it.totals.getValue("USD") }
        val iOwe = scoped.youOwe.associate { it.key to it.youOweTotals.getValue("USD") }
        assertEquals(pairwise.filterKeys { it.second == me }.mapKeys { it.key.first }, owedToMe)
        assertEquals(pairwise.filterKeys { it.first == me }.mapKeys { it.key.second }, iOwe)
        assertEquals(PeopleScope.Group("nyc"), scoped.scope)
        // DC is out of scope, so it never shows on Purity's page either.
        assertTrue(scoped.owing.flatMap { it.expenses }.none { it.groupId == "dc" })
    }

    @Test
    fun theOneTimeFilterKeepsOnlyOneTimeSplits() {
        val lines = listOf(line("nyc", "p", me, 1000), line("q1", "p", me, 250, quick = true), line("q2", me, "p", 80, quick = true))
        val people = buildPeople(me, lines, purityEverywhere, emptyList(), scope = PeopleScope.OneTime)
        assertEquals(mapOf("USD" to 250L), people.totals)
        assertEquals(mapOf("USD" to 80L), people.youOweTotals)
    }

    @Test
    fun aFilterNeverSplitsAPersonTheAllViewKeepsWhole() {
        // The link only holds because the two names are in different groups; scoping to NYC must not undo it.
        val r = roster(member("nyc", "pur", "Purity", placeholder = true), member("boston", "pookie", "Pookie", placeholder = true))
        val links = listOf(NameLink("l1", "pookie", "pur", LinkKind.SAME))
        val lines = listOf(line("nyc", "pur", me, 100), line("boston", "pookie", me, 200))
        val scoped = buildPeople(me, lines, r, links, scope = PeopleScope.Group("nyc")).owing.single()
        assertEquals(setOf("pur", "pookie"), scoped.memberIds)
        assertEquals(mapOf("USD" to 100L), scoped.totals)
    }

    @Test
    fun settledMeansHistoryInScopeAndNothingOutstandingEitherWay() {
        val r = roster(member("nyc", "a", "Ann"), member("nyc", "b", "Bea"), member("nyc", "c", "Cal"), member("nyc", "d", "Dee"))
        val lines =
            listOf(
                line("nyc", "a", me, 0),
                line("nyc", me, "b", 0),
                line("nyc", me, "c", 400),
            )
        val people = buildPeople(me, lines, r, emptyList())
        // Ann owed you and paid; you owed Bea and paid. Cal you still owe; Dee never had a bill with you.
        assertEquals(listOf("Ann", "Bea"), people.settled.map { it.name })
        assertEquals(listOf("Cal"), people.youOwe.map { it.name })
    }

    @Test
    fun filterOptionsListActiveAndRecentlySettledGroupsThenOneTime() {
        val lines =
            listOf(
                line("zoo", "p", me, 100),
                line("apt", me, "p", 50),
                line("old", "p", me, 0),
                line("recent", "p", me, 0),
                line("never", "p", "k", 900),
                line("q1", "p", me, 0, quick = true),
                line("q2", me, "p", 10, quick = true),
            )
        val options =
            scopeOptions(
                me,
                lines,
                today = LocalDate(2026, 11, 28),
                lastPaymentDays = mapOf("old" to "2026-10-20", "recent" to "2026-11-01", "q1" to "2026-01-01"),
            )
        assertEquals(
            listOf(PeopleScope.All, PeopleScope.Group("apt"), PeopleScope.Group("recent"), PeopleScope.Group("zoo"), PeopleScope.OneTime),
            options.map { it.scope },
        )
        assertEquals("Apt", options[1].name)
    }

    @Test
    fun filterOptionsAreJustAllWhenNothingQualifies() {
        val options = scopeOptions(me, listOf(line("nyc", "p", me, 0)), today = LocalDate(2026, 11, 28))
        assertEquals(listOf(ScopeOption(PeopleScope.All)), options)
    }
}
