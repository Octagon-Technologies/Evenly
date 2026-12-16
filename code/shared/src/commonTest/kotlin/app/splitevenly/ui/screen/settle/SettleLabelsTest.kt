package app.splitevenly.ui.screen.settle

import app.splitevenly.domain.people.SplitTarget
import app.splitevenly.domain.people.checkSplit
import app.splitevenly.domain.people.oldestFirst
import app.splitevenly.domain.settlement.NetLine
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.ui.screen.people.CashStatus
import app.splitevenly.ui.screen.people.cashStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SettleLabelsTest {
    private fun net(
        youOwe: Long,
        theyOwe: Long,
    ) = NetPayment(
        listOf(NetLine("g", "a", "2026-12-01", true, youOwe), NetLine("g", "b", "2026-12-02", false, theyOwe)).filter { it.amountSubunits > 0 },
    )

    @Test
    fun theButtonAndTheTotalFollowWhoPays() {
        assertEquals("Pay Cynthia" to "You pay Cynthia", net(10000, 5000).let { settleAction(it, "Cynthia") to settleResult(it, "Cynthia") })
        assertEquals("Record payment" to "Cynthia pays you", net(2000, 6000).let { settleAction(it, "Cynthia") to settleResult(it, "Cynthia") })
    }

    @Test
    fun nothingToPayIsExplainedOnTap() {
        assertNull(settleProblem(net(10000, 5000)))
        assertNotNull(settleProblem(net(5000, 5000)))
        assertNotNull(settleProblem(net(0, 0)))
    }

    private val targets = listOf(SplitTarget("g", 5000, "2026-12-01"))

    private fun status(paid: Long): CashStatus = cashStatus(paid, 5000, checkSplit(paid, oldestFirst(paid, targets), targets), false, "USD")

    @Test
    fun aPartPaymentSavesAndSaysWhatIsLeft() {
        assertEquals(CashStatus("$30.00 of $50.00", "$20.00 left", ok = true), status(3000))
        assertEquals(CashStatus("$50.00 of $50.00", "Adds up", ok = true), status(5000))
    }

    @Test
    fun nothingOrTooMuchDoesNotSave() {
        assertEquals("Enter an amount" to false, status(0).let { it.remark to it.ok })
        assertEquals("$10.00 over" to false, status(6000).let { it.remark to it.ok })
    }

    @Test
    fun anEditedSplitMustPlaceAllOfIt() {
        val split = cashStatus(5000, 5000, checkSplit(5000, mapOf("g" to 4000L), targets), editing = true, currency = "USD")
        assertEquals("$10.00 not placed" to false, split.remark to split.ok)
    }
}
