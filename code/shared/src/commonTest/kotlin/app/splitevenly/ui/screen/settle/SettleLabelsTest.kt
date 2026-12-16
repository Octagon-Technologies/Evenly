package app.splitevenly.ui.screen.settle

import app.splitevenly.domain.settlement.CashPlan
import app.splitevenly.domain.settlement.NetLine
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.ui.screen.people.CashNote
import app.splitevenly.ui.screen.people.LastPaymentUi
import app.splitevenly.ui.screen.people.cashNote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SettleLabelsTest {
    private fun net(
        youOwe: Long,
        theyOwe: Long,
    ) = NetPayment(
        listOf(NetLine("g", "a", "2026-12-01", true, youOwe), NetLine("g", "b", "2026-12-02", false, theyOwe)).filter {
            it.amountSubunits >
                0
        },
    )

    @Test
    fun theButtonAndTheTotalFollowWhoPays() {
        assertEquals(
            "Pay Cynthia" to "You pay Cynthia",
            net(10000, 5000).let { settleAction(it, "Cynthia") to settleResult(it, "Cynthia") },
        )
        assertEquals(
            "Record payment" to "Cynthia pays you",
            net(2000, 6000).let {
                settleAction(it, "Cynthia") to
                    settleResult(it, "Cynthia")
            },
        )
    }

    @Test
    fun nothingToPayIsExplainedOnTap() {
        assertNull(settleProblem(net(10000, 5000)))
        assertNotNull(settleProblem(net(5000, 5000)))
        assertNotNull(settleProblem(net(0, 0)))
    }

    private val owesFifty = net(5000, 0)

    private fun note(
        paid: Long,
        ticked: NetPayment = owesFifty,
        all: NetPayment = ticked,
        viewerPays: Boolean = true,
        last: LastPaymentUi? = null,
        showsTicks: Boolean = true,
    ) = cashNote(CashPlan(ticked, all, viewerPays, paid), ticked, all, viewerPays, "Cynthia", "USD", last, showsTicks)

    @Test
    fun payingBackExtraTalksAboutWhatIsLeftNotAboutTicks() {
        val bowling = NetLine("g", "bowling", "2026-12-05", true, 106)
        val extra = NetLine("g", "x", "2026-12-06", true, 788, isExtra = true)

        fun payBack(paid: Long) = note(paid, NetPayment(listOf(extra)), NetPayment(listOf(bowling, extra)), showsTicks = false)
        assertEquals(CashNote("$1.06 left after this."), payBack(788))
        assertEquals(CashNote("$0.06 left after this."), payBack(888))
        assertEquals(CashNote("Clears what you owe."), payBack(894))
        assertEquals("$1.06 more than you owe", payBack(1000).title)
    }

    @Test
    fun upToWhatIsOwedIsNotAWarning() {
        assertEquals(CashNote("Enter how much was paid."), note(0))
        assertEquals(CashNote("$20.00 left after this."), note(3000))
        assertEquals(CashNote("Clears what you owe."), note(5000))
    }

    @Test
    fun moreThanIsOwedWarnsAndSaysWhereItGoes() {
        assertEquals(
            CashNote(
                "Cynthia will owe you $80.00. This will be subtracted the next time you owe Cynthia money.",
                title = "$80.00 more than you owe",
            ),
            note(13000),
        )
        assertEquals(
            CashNote(
                "You will owe Cynthia $10.00. This will be subtracted the next time Cynthia owes you money.",
                title = "$10.00 more than Cynthia owes",
            ),
            note(7000, ticked = net(0, 6000), viewerPays = false),
        )
    }

    @Test
    fun onlyTheSameAmountAgainIsAPossibleDoublePayment() {
        val even = NetPayment(emptyList())
        val last = LastPaymentUi(2000, "Dec 14")
        val twice = note(2000, ticked = even, last = last)
        assertEquals("Possible double payment", twice.title)
        assertEquals("$20.00 to Cynthia is already recorded on Dec 14. If this is a new payment, Cynthia will owe you $20.00.", twice.body)
        assertEquals("$25.00 more than you owe", note(2500, ticked = even, last = last).title)
        // Owing it makes the same amount twice ordinary.
        assertNull(note(2000, last = last).title)
    }

    @Test
    fun pastWhatIsTickedPaysTheRestBeforeItIsExtra() {
        val all =
            NetPayment(listOf(NetLine("g", "a", "2026-12-01", true, 2000), NetLine("g", "b", "2026-12-02", true, 3000)))
        val ticked = NetPayment(all.lines.take(1))
        val rest = CashPlan(ticked, all, viewerPays = true, paidSubunits = 4000)
        assertEquals(all.lines, rest.net.lines)
        assertEquals(0L, rest.extraSubunits)
        assertEquals("$20.00 more than you ticked, so it pays everything, oldest first.", note(4000, ticked, all).body)
        assertEquals("$10.00 more than you owe", note(6000, ticked, all).title)
    }

    @Test
    fun payingTickedBillsBeyondWhatTheOtherSideOwesCountsBothInWhatIsOwedBack() {
        // You owe 20 and they owe 50: ticking only yours and paying 30 leaves them owing 60.
        val plan = CashPlan(net(2000, 0), net(2000, 5000), viewerPays = true, paidSubunits = 3000)
        assertEquals(1000L, plan.extraSubunits)
        assertEquals(6000L, plan.owedBackSubunits)
    }
}
