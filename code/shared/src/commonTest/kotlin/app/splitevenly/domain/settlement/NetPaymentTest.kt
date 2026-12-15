package app.splitevenly.domain.settlement

import app.splitevenly.domain.people.oldestFirst
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NetPaymentTest {
    private fun mine(
        id: String,
        amount: Long,
        group: String = "lisbon",
        day: String = "2026-12-10",
    ) = NetLine(group, id, day, youOwe = true, amountSubunits = amount)

    private fun theirs(
        id: String,
        amount: Long,
        group: String = "lisbon",
        day: String = "2026-12-12",
    ) = NetLine(group, id, day, youOwe = false, amountSubunits = amount)

    private fun NetPayment.pay(cash: Long) = legs(oldestFirst(cash, targets))

    private val cynthia = NetPayment(listOf(mine("groceries", 3000), mine("hotel", 7000, day = "2026-12-08"), theirs("dinner", 5000)))

    @Test
    fun theDifferenceIsWhatGetsPaid() {
        assertTrue(cynthia.viewerPays)
        assertEquals(5000, cynthia.netSubunits)
        assertEquals(5000, cynthia.targets.single().balanceSubunits)
    }

    @Test
    fun payingInFullClearsBothSides() {
        assertEquals(
            listOf(
                NetLeg("lisbon", viewerPays = false, 5000, listOf("dinner")),
                NetLeg("lisbon", viewerPays = true, 10000, listOf("groceries", "hotel")),
            ),
            cynthia.pay(5000),
        )
    }

    @Test
    fun aPartPaymentStillCancelsTheSmallerSideInFull() {
        val legs = cynthia.pay(3000)
        assertEquals(5000, legs.single { !it.viewerPays }.amountSubunits)
        assertEquals(8000, legs.single { it.viewerPays }.amountSubunits)
    }

    @Test
    fun whenTheyOweMoreTheCashComesFromThem() {
        val net = NetPayment(listOf(mine("a", 2000), theirs("b", 6000)))
        assertEquals(false, net.viewerPays)
        assertEquals(4000, net.netSubunits)
        assertEquals(mapOf(true to 2000L, false to 6000L), net.pay(4000).associate { it.viewerPays to it.amountSubunits })
    }

    @Test
    fun aCancelOutAcrossGroupsIsPaidInEachGroup() {
        val net = NetPayment(listOf(mine("wifi", 2000, "flat"), theirs("hotel", 6000, "lisbon")))
        assertEquals(listOf("lisbon" to 4000L), net.targets.map { it.groupId to it.balanceSubunits })
        assertEquals(
            listOf(NetLeg("flat", true, 2000, listOf("wifi")), NetLeg("lisbon", false, 6000, listOf("hotel"))),
            net.pay(4000),
        )
    }

    @Test
    fun aGroupCancelsItsOwnTwoDirectionsBeforeReachingIntoAnother() {
        // The older group would win oldest first, but Lisbon's own $30 cancels inside Lisbon.
        val net =
            NetPayment(
                listOf(mine("old", 5000, "flat", "2026-10-01"), mine("new", 4000, "lisbon", "2026-12-01"), theirs("x", 3000, "lisbon")),
            )
        assertEquals(mapOf("flat" to 5000L, "lisbon" to 1000L), net.targets.associate { it.groupId to it.balanceSubunits })
    }

    @Test
    fun evenSidesNeedNoCash() {
        val net = NetPayment(listOf(mine("a", 5000), theirs("b", 5000)))
        assertEquals(0, net.netSubunits)
        assertTrue(net.targets.isEmpty())
        assertEquals(listOf(5000L, 5000L), net.legs(emptyMap()).map { it.amountSubunits })
    }

    @Test
    fun noLegEverPaysMoreThanItsLinesAndTheBalanceMovesByExactlyTheCash() {
        val random = Random(7)
        repeat(500) { run ->
            val lines =
                List(random.nextInt(1, 9)) { i ->
                    NetLine("g${random.nextInt(3)}", "e$i", "2026-12-0${random.nextInt(1, 9)}", random.nextBoolean(), random.nextLong(1, 9999))
                }
            val net = NetPayment(lines)
            assertEquals(net.netSubunits, net.targets.sumOf { it.balanceSubunits }, "run $run")
            if (net.netSubunits == 0L) return@repeat
            val cash = random.nextLong(1, net.netSubunits + 1)
            val legs = net.pay(cash)
            legs.forEach { leg ->
                val owed = lines.filter { it.groupId == leg.groupId && it.youOwe == leg.viewerPays }.sumOf { it.amountSubunits }
                assertTrue(leg.amountSubunits in 1..owed, "run $run")
            }
            val paidByPayer = legs.filter { it.viewerPays == net.viewerPays }.sumOf { it.amountSubunits }
            val paidByOther = legs.filter { it.viewerPays != net.viewerPays }.sumOf { it.amountSubunits }
            assertEquals(cash, paidByPayer - paidByOther, "run $run")
            assertEquals(if (net.viewerPays) net.theyOweSubunits else net.youOweSubunits, paidByOther, "run $run")
        }
    }

    @Test
    fun cashAboveTheNetIsPaidAhead() {
        val legs = cynthia.legs(oldestFirst(5000, cynthia.targets), extraSubunits = 8000, extraGroupId = "lisbon")
        assertEquals(NetLeg("lisbon", true, 18000, listOf("groceries", "hotel"), 8000), legs.single { it.viewerPays })
    }

    @Test
    fun payingAheadInAnotherGroupIsItsOwnLeg() {
        val legs = cynthia.legs(oldestFirst(5000, cynthia.targets), extraSubunits = 8000, extraGroupId = "flat")
        assertEquals(NetLeg("flat", true, 8000, emptyList(), 8000), legs.last())
    }

    @Test
    fun payingAheadWithNothingOwedIsOnePlainPayment() {
        val legs = NetPayment(emptyList()).legs(emptyMap(), 10000, "lisbon", extraFromViewer = true)
        assertEquals(listOf(NetLeg("lisbon", true, 10000, emptyList(), 10000)), legs)
    }

    /** Cynthia owes $30 for a bill and $80 the viewer paid ahead: her cash clears the bill first. */
    @Test
    fun payingExtraBackHasNoBillUnderIt() {
        val extra = theirs("extra-1", 8000).copy(isExtra = true)
        val net = NetPayment(listOf(theirs("dinner", 3000), extra))
        assertEquals(NetLeg("lisbon", false, 11000, listOf("dinner"), 8000), net.pay(11000).single())
        assertEquals(NetLeg("lisbon", false, 2000, listOf("dinner"), 0), net.pay(2000).single())
        assertEquals(NetLeg("lisbon", false, 8000, emptyList(), 8000), NetPayment(listOf(extra)).pay(8000).single())
    }
}
