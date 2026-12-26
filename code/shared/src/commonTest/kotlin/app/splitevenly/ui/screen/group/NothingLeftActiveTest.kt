package app.splitevenly.ui.screen.group

import app.splitevenly.ui.components.icon.EvIcons
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NothingLeftActiveTest {
    private fun day(vararg settled: Boolean) =
        ExpenseDayUi("Today", settled.mapIndexed { i, s -> ExpenseItemUi("e$i", "Snack", "You paid", EvIcons.Receipt, 1.0, 1.0, settled = s) })

    @Test
    fun aGroupWhoseOnlyExpenseIsSettledSaysSo() {
        assertTrue(nothingLeftActive(ExpensesState.Populated, "Active", listOf(day(true)), filterActive = false))
    }

    @Test
    fun anyOpenExpenseKeepsTheList() {
        assertFalse(nothingLeftActive(ExpensesState.Populated, "Active", listOf(day(true), day(true, false)), filterActive = false))
    }

    @Test
    fun loadingEmptyFilteredAndOtherTabsKeepTheirOwnState() {
        val settled = listOf(day(true))
        assertFalse(nothingLeftActive(ExpensesState.Loading, "Active", emptyList(), filterActive = false))
        assertFalse(nothingLeftActive(ExpensesState.Empty, "Active", emptyList(), filterActive = false))
        assertFalse(nothingLeftActive(ExpensesState.Populated, "Active", settled, filterActive = true))
        assertFalse(nothingLeftActive(ExpensesState.Populated, "Settled", settled, filterActive = false))
    }
}
