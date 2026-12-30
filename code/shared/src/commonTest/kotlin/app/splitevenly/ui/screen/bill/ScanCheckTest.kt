package app.splitevenly.ui.screen.bill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScanCheckTest {
    private fun line(label: String, total: Long, quantity: Int = 1) = editBillItemUi(null, label, quantity, total)

    private fun bill(vararg items: EditBillItemUi, tax: String = "", discount: String = "", verified: Boolean = true) =
        EditBillState("", items.toList(), tax, "", "", "", discount, verified)

    private val burger = line("Burger", 2274)
    private val fries = line("Fries", 1424)
    private val first = bill(burger, fries, tax = "6.32")

    @Test
    fun theSameReadingChangesNothing() {
        val settled = settleScan(first, first, first)
        assertEquals(first, settled.state)
        assertTrue(settled.corrected.isEmpty())
    }

    @Test
    fun aBetterSpellingIsTakenWithoutANotice() {
        val final = bill(line("Bacon Burger", 2274), fries, tax = "6.32")
        val settled = settleScan(first, first, final)
        assertEquals("Bacon Burger", settled.state.items.first().label)
        assertTrue(settled.corrected.isEmpty())
    }

    @Test
    fun correctedAmountsAreAppliedAndNamed() {
        val final = bill(line("Burger", 2374), fries, tax = "5.32")
        val settled = settleScan(first, first, final)
        assertEquals(final, settled.state)
        assertEquals(listOf("Burger", "the tax"), settled.corrected)
    }

    @Test
    fun anEditedLineStaysAndTheOthersAreCorrected() {
        val mine = line("Fries for Sam", 1424)
        val final = bill(line("Burger", 2374), fries, tax = "5.32")
        val settled = settleScan(first, first.copy(items = listOf(burger, mine)), final)
        assertEquals(listOf(2374L, 1424L), settled.state.items.map { priceToSubunits(it.totalText) })
        assertEquals("Fries for Sam", settled.state.items.last().label)
        assertTrue(settled.state.verified)
    }

    @Test
    fun aCorrectionToALineTheyEditedWarnsInsteadOfOverwriting() {
        val mine = line("Burger", 2000)
        val final = bill(line("Burger", 2374), fries, tax = "5.32")
        val settled = settleScan(first, first.copy(items = listOf(mine, fries)), final)
        assertEquals(2000L, priceToSubunits(settled.state.items.first().totalText))
        assertFalse(settled.state.verified)
    }

    @Test
    fun typingTheRightAmountThemselvesNeedsNoWarning() {
        val final = bill(line("Burger", 2374), fries, tax = "5.32")
        val settled = settleScan(first, bill(line("Burger", 2374), fries, tax = "5.32"), final)
        assertEquals(final, settled.state)
        assertTrue(settled.state.verified)
        assertTrue(settled.corrected.isEmpty())
    }

    @Test
    fun aLineTheyAddedOrRemovedSurvives() {
        val extra = line("Coke", 300)
        val added = settleScan(first, first.copy(items = listOf(burger, fries, extra)), first)
        assertEquals(listOf(burger, fries, extra), added.state.items)
        val removed = settleScan(first, first.copy(items = listOf(fries)), first)
        assertEquals(listOf(fries), removed.state.items)
        assertTrue(added.state.verified && removed.state.verified)
    }

    @Test
    fun differentLinesReplaceAnUntouchedListButNeverAnEditedOne() {
        val final = bill(line("Burger", 2274), line("Fries", 712), line("Fries", 712), tax = "6.32")
        assertEquals(3, settleScan(first, first, final).state.items.size)
        assertEquals(listOf("Fries", "Fries"), settleScan(first, first, final).corrected)
        val edited = first.copy(items = listOf(line("My burger", 2274), fries))
        val kept = settleScan(first, edited, final)
        assertEquals(edited.items, kept.state.items)
        assertFalse(kept.state.verified)
    }

    @Test
    fun theSameLinesInAnotherOrderNeverDoubleOne() {
        val final = bill(fries, burger, tax = "6.32")
        val edited = first.copy(items = listOf(line("My burger", 2274), fries))
        val settled = settleScan(first, edited, final)
        assertEquals(edited.items, settled.state.items)
        assertTrue(settled.state.verified)
        assertTrue(settled.corrected.isEmpty())
    }

    @Test
    fun aFreeLineOnlyOneReadListsIsNotACorrection() {
        val final = bill(burger, fries, line("No onions", 0), tax = "6.32")
        val settled = settleScan(first, first, final)
        assertEquals(3, settled.state.items.size)
        assertTrue(settled.corrected.isEmpty())
    }

    @Test
    fun aFailedCheckKeepsTheItemsAndWarns() {
        val settled = settleScan(first, first, null)
        assertEquals(first.items, settled.state.items)
        assertFalse(settled.state.verified)
    }

    @Test
    fun aFullReadThatDoesNotAddUpNeverReplacesOneThatDid() {
        val final = bill(line("Burger", 9999), fries, verified = false)
        val settled = settleScan(first, first, final)
        assertEquals(first.items, settled.state.items)
        assertFalse(settled.state.verified)
        val unsure = first.copy(verified = false)
        assertEquals(final.items, settleScan(unsure, unsure, final).state.items)
    }

    @Test
    fun longListsOfCorrectionsAreShortened() {
        assertEquals("Fries", correctedNames(listOf("Fries")))
        assertEquals("Fries and the tax", correctedNames(listOf("Fries", "the tax")))
        assertEquals("Fries, Burger and 2 more", correctedNames(listOf("Fries", "Burger", "Coke", "the tax")))
    }
}
