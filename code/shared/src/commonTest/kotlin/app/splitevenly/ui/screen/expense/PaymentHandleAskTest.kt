package app.splitevenly.ui.screen.expense

import app.splitevenly.domain.settlement.PaymentApp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaymentHandleAskTest {
    private val names = mapOf("me" to "Andrew", "m" to "maya", "j" to "Jo", "s" to "Sam", "k" to "Kim")
    private val dollars = { subunits: Long -> "$" + (subunits / 100) }

    private fun ask(
        payer: String = "me",
        shares: List<Pair<String, Long>>,
    ) = handleAskFor("me", payer, "Groceries", "USD", shares, nameOf = { names[it] })

    @Test
    fun noAskWhenSomeoneElsePaid() {
        assertNull(ask(payer = "m", shares = listOf("me" to 3200L, "m" to 3200L)))
    }

    @Test
    fun noAskWhenOnlyThePayerHasAShare() {
        assertNull(ask(shares = listOf("me" to 9600L, "m" to 0L)))
    }

    @Test
    fun debtorsExcludeThePayerAndCapitalizeNames() {
        val a = ask(shares = listOf("me" to 3200L, "m" to 3200L, "j" to 3200L))!!
        assertEquals(listOf("Maya", "Jo"), a.debtors.map { it.name })
    }

    @Test
    fun summaryForOneTwoThreeAndManyDebtors() {
        assertEquals("Maya owes you $32", handleAskSummary(ask(shares = listOf("m" to 3200L))!!, dollars))
        assertEquals(
            "Maya and Jo owe you $32 each",
            handleAskSummary(ask(shares = listOf("m" to 3200L, "j" to 3200L))!!, dollars),
        )
        assertEquals(
            "Maya, Jo and Sam owe you $32 each",
            handleAskSummary(ask(shares = listOf("m" to 3200L, "j" to 3200L, "s" to 3200L))!!, dollars),
        )
        assertEquals(
            "Maya, Jo and 2 others owe you $32 each",
            handleAskSummary(ask(shares = listOf("m" to 3200L, "j" to 3200L, "s" to 3200L, "k" to 3200L))!!, dollars),
        )
    }

    @Test
    fun unequalSharesSayTheTotal() {
        assertEquals(
            "Maya and Jo owe you $50",
            handleAskSummary(ask(shares = listOf("m" to 2000L, "j" to 3000L))!!, dollars),
        )
    }

    @Test
    fun showsOnlyWithoutAHandleAndAtMostThreeTimes() {
        assertTrue(shouldShowHandleAsk(emptyMap(), timesShown = 0))
        assertTrue(shouldShowHandleAsk(mapOf(PaymentApp.VENMO to " "), timesShown = 2))
        assertFalse(shouldShowHandleAsk(emptyMap(), timesShown = HANDLE_ASK_MAX_SHOWS))
        assertFalse(shouldShowHandleAsk(mapOf(PaymentApp.ZELLE to "a@b.com"), timesShown = 0))
    }

    @Test
    fun previewNamesSomeoneWithTheAppWhenThereIsOne() {
        val a = handleAskFor("me", "me", "Tacos", "USD", listOf("m" to 1000L, "j" to 1000L), { names[it] }) { it == "j" }!!
        assertEquals("Jo", a.previewDebtor.name)
        val none = handleAskFor("me", "me", "Tacos", "USD", listOf("m" to 1000L), { names[it] }) { false }!!
        assertEquals("Maya", none.previewDebtor.name)
    }
}
