package app.splitevenly.domain.settlement

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `docs/features/overpayments.md`: what extra money does, with Andrew paying Cynthia. */
class ExtraMoneyTest {
    private fun owes(
        id: String,
        remaining: Long,
        day: String = "2026-12-10",
        from: String = "andrew",
        to: String = "cynthia",
        group: String = "lisbon",
        currency: String = "USD",
    ) = ShareDebt(id, group, from, to, currency, day, id, remaining)

    private fun extra(
        amount: Long,
        from: String = "andrew",
        to: String = "cynthia",
        group: String = "lisbon",
        currency: String = "USD",
    ) = ExtraMoney(group, from, to, currency, amount, "2026-12-14")

    @Test
    fun withNoBillsItIsAllLeft() {
        assertEquals(listOf(extra(8000)), spreadExtra(listOf(owes("groceries", 0)), listOf(extra(8000))).left)
    }

    @Test
    fun theNextBillUsesItUp() {
        val r = spreadExtra(listOf(owes("groceries", 0), owes("train", 6000, "2026-12-18")), listOf(extra(8000)))
        assertEquals(0, r.remainingByShare["train"])
        assertEquals(mapOf("train" to 6000L), r.coveredByShare)
        assertEquals(2000, r.left.single().amountSubunits)
    }

    @Test
    fun aBillBiggerThanTheExtraKeepsTheRestOwed() {
        val r = spreadExtra(listOf(owes("train", 10000)), listOf(extra(8000)))
        assertEquals(2000, r.remainingByShare["train"])
        assertTrue(r.left.isEmpty())
    }

    @Test
    fun theOldestBillComesFirstWhateverOrderRowsArriveIn() {
        val bills = listOf(owes("new", 5000, "2026-12-20"), owes("old", 5000, "2026-12-11"))
        for (order in listOf(bills, bills.reversed())) {
            assertEquals(mapOf("old" to 5000L, "new" to 1000L), spreadExtra(order, listOf(extra(6000))).coveredByShare)
        }
    }

    /** The bill is simply gone from the input, so what it used is left again. */
    @Test
    fun deletingTheBillGivesTheExtraBack() {
        assertEquals(8000, spreadExtra(emptyList(), listOf(extra(8000))).left.single().amountSubunits)
    }

    @Test
    fun aShareEditedDownAfterPayingLeavesExtra() {
        val r = spreadExtra(listOf(owes("dinner", -500)), emptyList())
        assertEquals(0, r.remainingByShare["dinner"])
        assertEquals(ExtraMoney("lisbon", "andrew", "cynthia", "USD", 500, "2026-12-10"), r.left.single())
    }

    @Test
    fun payingItBackCancelsIt() {
        val back = extra(8000, from = "cynthia", to = "andrew")
        assertTrue(spreadExtra(emptyList(), listOf(extra(8000), back)).left.isEmpty())
    }

    /** $60 of the $80 went on the train, then Cynthia sent the $20 left back: the train stays paid. */
    @Test
    fun payingBackWhatIsLeftKeepsTheCoveredBillCovered() {
        val back = extra(2000, from = "cynthia", to = "andrew")
        val r = spreadExtra(listOf(owes("train", 6000)), listOf(extra(8000), back))
        assertEquals(0, r.remainingByShare["train"])
        assertTrue(r.left.isEmpty())
    }

    @Test
    fun itNeverPaysAnotherGroupPersonCurrencyOrDirection() {
        val others =
            listOf(
                owes("flat", 1000, group = "flat"),
                owes("marcus", 1000, to = "marcus"),
                owes("euro", 1000, currency = "EUR"),
                owes("hers", 1000, from = "cynthia", to = "andrew"),
            )
        val r = spreadExtra(others, listOf(extra(8000)))
        assertTrue(r.coveredByShare.isEmpty())
        assertEquals(8000, r.left.single().amountSubunits)
    }

    /** No cent appears or disappears: what Andrew owes minus what he overpaid is the same before and after. */
    @Test
    fun spreadingNeverChangesTheDifferenceBetweenTwoPeople() {
        val random = Random(7)
        repeat(300) {
            val bills = List(random.nextInt(6)) { i -> owes("b$i", random.nextLong(-3000, 9000), "2026-12-${10 + random.nextInt(9)}") }
            val extras = List(random.nextInt(4)) { if (random.nextBoolean()) extra(random.nextLong(1, 9000)) else extra(random.nextLong(1, 9000), "cynthia", "andrew") }
            val before = bills.sumOf { it.remainingSubunits } - extras.sumOf { if (it.fromUserId == "andrew") it.amountSubunits else -it.amountSubunits }
            val r = spreadExtra(bills, extras)
            val after = r.remainingByShare.values.sum() - r.left.sumOf { if (it.fromUserId == "andrew") it.amountSubunits else -it.amountSubunits }
            assertEquals(before, after)
            assertTrue(r.left.size <= 1 && r.remainingByShare.values.all { it >= 0 })
        }
    }
}
