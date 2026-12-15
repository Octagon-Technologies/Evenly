package app.splitevenly.domain.settlement

import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.ui.navigation.cancelOutText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A netted payment is several ledger rows; every screen has to read it as the one payment the two people made. */
class RecordedPaymentTest {
    private fun row(
        id: String,
        group: String,
        mePays: Boolean,
        amount: Long,
        link: String? = "L",
        at: Long = 10,
    ) = SettlementRecord(
        id = SettlementId(id),
        groupId = GroupId(group),
        fromUserId = UserId(if (mePays) "me" else "priya"),
        toUserId = UserId(if (mePays) "priya" else "me"),
        paymentCurrency = "USD",
        paymentAmountSubunits = amount,
        settledAt = at,
        notes = null,
        linkId = link,
    )

    private val names = mapOf("lisbon" to "Lisbon", "flat" to "Flat bills", "ski" to "Ski")

    private fun text(s: ScopedPayment) = cancelOutText(s, "USD") { names[it] }

    private val twoGroups = recordedPayments(listOf(row("a", "flat", false, 2000), row("b", "lisbon", true, 5200)), "me").single()

    @Test
    fun linkedRows_readAsTheCashThatMoved() {
        assertEquals(3200, twoGroups.cashSubunits)
        assertTrue(twoGroups.viewerPaid)
        assertEquals("b", twoGroups.primary.id.value)
        assertEquals(null to "$20.00 cancelled out", text(twoGroups.within { true }!!))
    }

    @Test
    fun aFilter_namesTheGroupOnTheOtherSideOfTheCancelOut() {
        val flat = twoGroups.within { it == "flat" }!!
        assertEquals(2000, flat.amountSubunits)
        assertEquals("Cancelled out with Lisbon" to null, text(flat))

        val lisbon = twoGroups.within { it == "lisbon" }!!
        assertEquals(3200, lisbon.amountSubunits)
        assertEquals(null to "$20.00 cancelled out with Flat bills", text(lisbon))

        assertNull(twoGroups.within { it == "ski" })
    }

    @Test
    fun cashSpreadOverSeveralGroups_neverInventsTheSplit() {
        val p =
            recordedPayments(
                listOf(row("a", "flat", false, 2000), row("b", "lisbon", true, 3000), row("c", "ski", true, 1500)),
                "me",
            ).single()
        assertEquals(2500, p.cashSubunits)
        val lisbon = p.within { it == "lisbon" }!!
        assertNull(lisbon.cancelledSubunits)
        assertEquals(null to "Part cancelled out with Flat bills", text(lisbon))
    }

    @Test
    fun plainPayments_andOtherPeoplesPayments() {
        val mine = row("a", "flat", true, 500, link = null, at = 1)
        val newer = row("b", "flat", false, 700, link = null, at = 2)
        val theirs = mine.copy(id = SettlementId("x"), fromUserId = UserId("joe"))
        val list = recordedPayments(listOf(mine, newer, theirs), "me")
        assertEquals(listOf("b", "a"), list.map { it.primary.id.value })
        assertEquals(null to null, text(list.first().within { true }!!))
    }
}
