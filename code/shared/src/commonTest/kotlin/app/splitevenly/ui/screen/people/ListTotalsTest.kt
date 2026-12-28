package app.splitevenly.ui.screen.people

import app.splitevenly.domain.fx.combineBalance
import app.splitevenly.domain.people.GroupLabel
import app.splitevenly.domain.people.PeopleLine
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.people.RosterEntry
import app.splitevenly.domain.people.buildPeople
import app.splitevenly.ui.navigation.listCurrencyFor
import app.splitevenly.ui.navigation.listCurrencyKey
import kotlin.test.Test
import kotlin.test.assertEquals

/** Claude owes KES 2,400 and is owed $9.50; Steve and Joe owe $19.42 and $3.87 (the owner's People page, 2026-12-27). */
class ListTotalsTest {
    private val rates = mapOf("USD" to mapOf("KES" to 1.0 / 129.964789), "KES" to mapOf("USD" to 129.964789))

    private fun line(
        id: String,
        currency: String,
        debtor: String,
        creditor: String,
        amount: Long,
    ) = PeopleLine("g", "Trip", "🌴", false, id, id, "2026-12-10", currency, debtor, creditor, amount)

    private val summary =
        buildPeople(
            "me",
            listOf(
                line("a", "KES", "claude", "me", 240_000),
                line("b", "USD", "me", "claude", 950),
                line("c", "USD", "steve", "me", 1_942),
                line("d", "USD", "joe", "me", 387),
            ),
            listOf("claude", "steve", "joe").map { RosterEntry("g", "Trip", "🌴", it, it, isPlaceholder = false) },
            emptyList(),
        )

    private fun shownIn(
        target: String,
        summary: PeopleSummary = this.summary,
        rates: Map<String, Double> = this.rates.getValue(target),
    ) = (summary.owing + summary.youOwe).associate { it.key to combineBalance(it.totals, it.youOweTotals, target, rates) }

    @Test
    fun theTotalsAreTheRowsAddedUpInOneCurrency() {
        val shown = shownIn("USD")
        assertEquals(listOf(897L, 1_942L, 387L), listOf("claude", "steve", "joe").map { shown.getValue(it).totalSubunits })
        assertEquals(ListTotals(mapOf("USD" to 3_226L), emptyMap()), listTotals(summary, shown))
    }

    @Test
    fun theTotalsMatchTheRowsInTheOtherCurrencyToo() {
        val shown = shownIn("KES")
        assertEquals(ListTotals(mapOf("KES" to shown.values.sumOf { it.totalSubunits }), emptyMap()), listTotals(summary, shown))
    }

    @Test
    fun moneyWithNoRateStaysOnItsOwnLineAndSide() {
        val totals = listTotals(summary, shownIn("USD", rates = emptyMap()))
        // Claude's USD part runs the other way from the KES they owe, so it lands under "You owe".
        assertEquals(ListTotals(mapOf("KES" to 240_000L, "USD" to 2_329L), mapOf("USD" to 950L)), totals)
    }

    @Test
    fun beforeTheRatesAreReadEachCurrencyIsListed() {
        assertEquals(ListTotals(mapOf("KES" to 240_000L, "USD" to 2_329L), mapOf("USD" to 950L)), listTotals(summary, emptyMap()))
    }

    @Test
    fun aListShowsInItsPickThenItsGroupThenTheOnlyCurrencyThenYours() {
        val people = (summary.owing + summary.youOwe).distinctBy { it.key }
        val group = PeopleScope.Group("g")
        val labels = mapOf("g" to GroupLabel("g", "Trip", "🌴", isQuick = false, currency = "USD"))
        val pick = mapOf(listCurrencyKey(PeopleScope.All) to "EUR")
        assertEquals("EUR", listCurrencyFor(people, pick, PeopleScope.All, labels, "KES"))
        assertEquals("USD", listCurrencyFor(people, pick, group, labels, "KES"))
        assertEquals("KES", listCurrencyFor(people, emptyMap(), PeopleScope.All, labels, "KES"))
        assertEquals("USD", listCurrencyFor(people.filter { it.key != "claude" }, emptyMap(), PeopleScope.All, labels, "KES"))
    }
}
