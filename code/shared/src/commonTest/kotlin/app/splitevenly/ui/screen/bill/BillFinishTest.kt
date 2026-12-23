package app.splitevenly.ui.screen.bill

import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.expense.UnresolvedLine
import app.splitevenly.ui.navigation.finishRepairLines
import app.splitevenly.ui.screen.expense.BillPickUi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BillFinishTest {
    private val open = UnresolvedLine("rice", "Rice", 3, 1, ItemStatus.UNCLAIMED, 100)
    private val repair = UnresolvedLine("juice", "Passion Juice", 2, 3, ItemStatus.OVERCLAIMED, 200)

    @Test
    fun finishOnlyStopsForOverclaimedLines() {
        assertTrue(finishRepairLines(emptyList()).isEmpty())
        assertTrue(finishRepairLines(listOf(open)).isEmpty())
        assertEquals(listOf(repair), finishRepairLines(listOf(open, repair)))
    }

    @Test
    fun cardDistinguishesEmptyCompleteOpenAndRepair() {
        assertEquals("No items on this bill", BillPickUi(0, 0, false).heading)
        assertEquals("All 5 items assigned", BillPickUi(5, 5, true).heading)
        val partial = BillPickUi(5, 2, true, listOf(open, open.copy(itemId = "a"), open.copy(itemId = "b")))
        assertEquals("3 items still need someone", partial.heading)
        val mixed = partial.copy(unresolved = listOf(open, repair))
        assertEquals("Passion Juice needs fixing", mixed.heading)
        assertEquals(1, mixed.open.size)
        assertEquals(1, mixed.repairs.size)
    }
}
