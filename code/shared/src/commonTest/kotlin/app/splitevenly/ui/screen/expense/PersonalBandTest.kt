package app.splitevenly.ui.screen.expense

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PersonalBandTest {
    private val me = DetailShareUi("You", owedSubunits = 800, paidSubunits = 800, remainingSubunits = 0, me = true, payer = true)
    private val unclaimed = DetailShareUi("Unclaimed", owedSubunits = 800, paidSubunits = 0, remainingSubunits = 800, unclaimed = true)

    private fun friend(
        owed: Long,
        paid: Long,
    ) = DetailShareUi("Bea", owedSubunits = owed, paidSubunits = paid, remainingSubunits = owed - paid)

    @Test
    fun unclaimedItemsAreNotOwedToThePayer() {
        val band = assertNotNull(personalBand(listOf(me, friend(600, 0), friend(600, 0), unclaimed), "USD"))
        assertEquals("You're owed back", band.label)
        assertEquals("$12.00", band.amount)
        assertEquals("Collected $0.00 of $12.00", band.caption)
    }

    @Test
    fun unclaimedItemsKeepAPaidBillFromReadingAsDone() {
        val band = assertNotNull(personalBand(listOf(me, friend(600, 600), unclaimed), "USD"))
        assertEquals("Waiting for item picks", band.label)
        assertNull(band.amount)
        assertFalse(band.done)
    }

    @Test
    fun aFullyClaimedPaidBillIsDone() {
        val band = assertNotNull(personalBand(listOf(me, friend(600, 600)), "USD"))
        assertEquals("Everyone paid you back", band.label)
        assertTrue(band.done)
    }

    @Test
    fun noBandBeforeAnyoneElseClaims() {
        assertNull(personalBand(listOf(me, unclaimed), "USD"))
    }

    @Test
    fun aParticipantSeesOnlyTheirOwnShare() {
        val mine = DetailShareUi("You", owedSubunits = 600, paidSubunits = 200, remainingSubunits = 400, me = true)
        val payer = DetailShareUi("Bea", owedSubunits = 800, paidSubunits = 800, remainingSubunits = 0, payer = true)
        val band = assertNotNull(personalBand(listOf(payer, mine, unclaimed), "USD"))
        assertEquals("You still owe", band.label)
        assertEquals("$4.00", band.amount)
    }
}
