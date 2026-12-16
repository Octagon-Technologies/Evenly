package app.splitevenly.ui.screen.people

import app.splitevenly.core.time.localNoonEpochMillis
import app.splitevenly.domain.people.PeopleLine
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.RosterEntry
import app.splitevenly.domain.people.buildPeople
import app.splitevenly.ui.screen.settle.PaymentUi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PersonPageTest {
    private fun person(vararg lines: Triple<Boolean, Long, String>) =
        buildPeople(
            "me",
            lines.mapIndexed { i, (youOwe, amount, currency) ->
                val (debtor, creditor) = if (youOwe) "me" to "cyn" else "cyn" to "me"
                PeopleLine("g", "Lisbon", "💸", false, "e$i", "Dinner", "2026-12-10", currency, debtor, creditor, amount)
            },
            listOf(RosterEntry("g", "Lisbon", "💸", "cyn", "cynthia", isPlaceholder = false)),
            emptyList(),
        ).everyone.single()

    @Test
    fun theHeroIsTheDifferenceWithBothSidesUnderIt() {
        val net = personNets(person(Triple(true, 10000L, "USD"), Triple(false, 5000L, "USD"))).single()
        assertEquals(PersonNetUi("USD", youOwe = true, netSubunits = 5000, youOweSubunits = 10000, theyOweSubunits = 5000), net)
        assertTrue(net.bothWays)
    }

    @Test
    fun currenciesKeepTheirOwnLineLargestFirst() {
        val nets = personNets(person(Triple(true, 2000L, "USD"), Triple(false, 9000L, "EUR")))
        assertEquals(listOf("EUR" to false, "USD" to true), nets.map { it.currency to it.youOwe })
        assertTrue(nets.none { it.bothWays })
    }

    @Test
    fun anEvenPairHasNothingToSettle() {
        assertTrue(personNets(person(Triple(true, 2000L, "USD"), Triple(false, 2000L, "USD"))).isEmpty())
    }

    @Test
    fun aPaymentSitsAboveTheExpensesOfItsDayAndMonthsRunNewestFirst() {
        fun expense(
            id: String,
            day: String,
        ) = PersonExpense(id, "g", "Lisbon", false, id, day, "USD", 100, alias = null, paid = true)
        val payment = PaymentUi("p", "Cynthia", byMe = false, amountSubunits = 200, settledAt = localNoonEpochMillis("2026-12-02")!!)
        val timeline = personTimeline(listOf(expense("old", "2026-11-30"), expense("same", "2026-12-02")), listOf(payment))
        assertEquals(listOf("December 2026", "November 2026"), timeline.keys.toList())
        assertEquals(listOf("p-p", "e-gsame"), timeline.getValue("December 2026").map { it.key })
    }
}
