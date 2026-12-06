package app.splitevenly.ui.screen.expense

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.expense.ExpenseShare
import app.splitevenly.domain.expense.ExpenseWithShares
import kotlin.test.Test
import kotlin.test.assertEquals

/** A new expense starts in the group's last split method, and keeps its percentages. */
class RememberedSplitTest {
    private fun last(
        mode: String,
        vararg shares: Pair<String, Double?>,
    ) = ExpenseWithShares(
        expense =
            Expense(
                id = ExpenseId("e"),
                groupId = GroupId("g"),
                title = "Dinner",
                amountSubunits = 10_000,
                currency = "USD",
                expenseDate = "2026-11-28",
                payerUserId = UserId("bob"),
                splitMode = mode,
                status = "ACTIVE",
                notes = null,
                createdBy = UserId("bob"),
                createdAt = 0,
                rowVersion = 1,
            ),
        shares =
            shares.map { (id, pct) ->
                ExpenseShare(id = "s-$id", userId = UserId(id), owedSubunits = 0, remainingSubunits = 0, sharePercentage = pct)
            },
    )

    @Test
    fun percent_split_carries_mode_and_percentages() {
        val r = rememberedSplitOf(last("PERCENT", "bob" to 60.0, "joy" to 40.0))
        assertEquals(SplitMode.Percent, r.mode)
        assertEquals(mapOf("bob" to "60", "joy" to "40"), r.percentText)
    }

    @Test
    fun even_or_no_history_starts_even() {
        assertEquals(RememberedSplit(SplitMode.Even), rememberedSplitOf(null))
        assertEquals(RememberedSplit(SplitMode.Even), rememberedSplitOf(last("EVEN", "bob" to null)))
    }

    @Test
    fun unpickable_modes_fall_back_to_even() {
        assertEquals(SplitMode.Even, rememberedSplitOf(last("EXACT", "bob" to null)).mode)
        assertEquals(SplitMode.Even, rememberedSplitOf(last("ITEMIZED", "bob" to null)).mode)
    }

    @Test
    fun same_people_keep_percentages_new_people_reseed_even() {
        val state = DivideSplitState(null, rememberedSplitOf(last("PERCENT", "bob" to 60.0, "joy" to 40.0)))
        state.seed(listOf("bob", "joy"), setOf("bob", "joy"))
        assertEquals(mapOf("bob" to "60", "joy" to "40"), state.percentText)
        state.seed(listOf("bob", "joy", "ann"), setOf("bob", "joy", "ann"))
        assertEquals(setOf("bob", "joy", "ann"), state.percentText.keys)
        assertEquals("34", state.percentText["bob"])
    }
}
