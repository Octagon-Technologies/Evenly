package app.splitevenly.ui.screen.bill

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.expense.BillClaimView
import app.splitevenly.domain.expense.BillShareView
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.expense.servingSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals

class ServingReconciliationTest {
    private fun row(slot: String?, quantity: Int, vararg people: String) =
        AssignRowUi(slot, people.toList(), people.toList(), quantity, 0)

    @Test
    fun quantityDropKeepsEveryServingAndTakeOffRemovesSharedServingWhole() {
        val item = ClaimItemUi("i", "Juice", 2, 1200,
            listOf(row("i__slot2", 1, "c"), row("i__slot0", 1, "a", "b"), row("i__slot1", 1, "d")),
            ItemStatus.OVERCLAIMED)
        val before = item.servingSnapshot()
        assertEquals(listOf(setOf("a", "b"), setOf("d"), setOf("c")), before.slots)
        assertEquals(-1, item.leftQty)
        assertEquals("The bill only has 2 servings. Yet 3 servings have been assigned.", item.overMessage)
        assertEquals(listOf(setOf("d"), setOf("c")), before.takeOff(0))
        assertEquals(before.slots, before.copy(quantity = 3).slots)
    }

    @Test
    fun legacyQuantityAndNewEmptySlotsMatchTheStaleCheck() {
        val item = ClaimItemUi("i", "Juice", 4, 1200, listOf(row(null, 2, "a")), ItemStatus.UNCLAIMED)
        assertEquals(listOf(setOf("a"), setOf("a"), emptySet(), emptySet()), item.servingSlots())
        val claim = BillClaimView("c", "i", UserId("a"), 2)
        assertEquals(item.servingSnapshot(), servingSnapshot("i", 4, listOf(claim), emptyList()))
        val legacy = BillShareView("s", "i", UserId("b"), UserId("a"))
        assertEquals(listOf(setOf("a"), setOf("a"), setOf("b"), setOf("b")),
            servingSnapshot("i", 4, listOf(claim), listOf(legacy)).slots)
    }

    @Test
    fun typedNamesOnServingsSwapForTheirSavedIds() {
        val typed = newPersonId("Zoe")
        val pick = ServingsPick(listOf(setOf("a", typed), emptySet(), setOf(typed)), mapOf(typed to "Zoe"))
        assertEquals(listOf(setOf("a", "zoe-id"), emptySet(), setOf("zoe-id")), pick.resolved(mapOf(typed to "zoe-id")))
    }

    @Test
    fun servingsSheetOpensForSeveralServingsOrARepairOnly() {
        fun item(quantity: Int, assigned: Int) =
            ClaimItemUi("i", "Juice", quantity, 1200, List(assigned) { row("i__slot$it", 1, "p$it") }, ItemStatus.UNCLAIMED)
        assertEquals(true, item(3, 0).opensServings)
        assertEquals(false, item(1, 1).opensServings)
        assertEquals(true, item(1, 2).opensServings)
    }
}
