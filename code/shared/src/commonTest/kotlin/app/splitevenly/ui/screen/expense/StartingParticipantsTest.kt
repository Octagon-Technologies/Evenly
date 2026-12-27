package app.splitevenly.ui.screen.expense

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.expense.ExpenseShare
import app.splitevenly.domain.expense.ExpenseWithShares
import app.splitevenly.domain.group.Member
import kotlin.test.Test
import kotlin.test.assertEquals

/** Who starts ticked on a new expense: last time's people, plus anyone it could not have left out on purpose. */
class StartingParticipantsTest {
    private fun member(
        id: String,
        joinedAt: Long = 0,
    ) = Member(UserId(id), id, isPlaceholder = false, isAdmin = false, joinedAt = joinedAt)

    private fun expense(
        createdAt: Long,
        createdBy: String,
        vararg people: String,
    ) = ExpenseWithShares(
        expense =
            Expense(
                id = ExpenseId("e$createdAt"),
                groupId = GroupId("g"),
                title = "Dinner",
                amountSubunits = 1_000,
                currency = "USD",
                expenseDate = "2026-12-27",
                payerUserId = UserId(createdBy),
                splitMode = "EVEN",
                status = "ACTIVE",
                notes = null,
                createdBy = UserId(createdBy),
                createdAt = createdAt,
                rowVersion = 1,
            ),
        shares = people.map { ExpenseShare(id = "s-$it", userId = UserId(it), owedSubunits = 0, remainingSubunits = 0) },
    )

    private val ann = member("ann")
    private val bob = member("bob")
    private val cy = member("cy")

    @Test
    fun someone_left_out_last_time_stays_out() {
        val history = listOf(expense(10, "ann", "ann", "bob"))
        assertEquals(setOf("ann", "bob"), startingParticipants(listOf(ann, bob, cy), history, UserId("ann")))
    }

    @Test
    fun someone_who_joined_since_is_ticked_for_everyone() {
        val history = listOf(expense(10, "ann", "ann", "bob"))
        val members = listOf(ann, bob, cy, member("new", joinedAt = 20))
        assertEquals(setOf("ann", "bob", "new"), startingParticipants(members, history, UserId("ann")))
    }

    @Test
    fun my_first_expense_ticks_me_even_if_others_added_one_after_i_joined() {
        val history = listOf(expense(30, "ann", "ann", "bob"))
        val members = listOf(ann, bob, member("me", joinedAt = 20))
        assertEquals(setOf("ann", "bob", "me"), startingParticipants(members, history, UserId("me")))
    }

    @Test
    fun once_i_have_added_one_without_me_i_stay_out() {
        val history = listOf(expense(30, "me", "ann", "bob"))
        val members = listOf(ann, bob, member("me", joinedAt = 20))
        assertEquals(setOf("ann", "bob"), startingParticipants(members, history, UserId("me")))
    }

    @Test
    fun a_backdated_expense_does_not_make_an_existing_member_look_new() {
        // Newest by bill date was created first; the later one is backdated below it.
        val history = listOf(expense(10, "ann", "ann", "bob"), expense(30, "ann", "ann", "bob"))
        val members = listOf(ann, bob, member("cy", joinedAt = 20))
        assertEquals(setOf("ann", "bob"), startingParticipants(members, history, UserId("ann")))
    }

    @Test
    fun no_history_or_nobody_left_from_it_ticks_everyone() {
        val members = listOf(ann, bob)
        assertEquals(setOf("ann", "bob"), startingParticipants(members, emptyList(), UserId("ann")))
        assertEquals(setOf("ann", "bob"), startingParticipants(members, listOf(expense(10, "gone", "gone")), UserId("ann")))
    }
}
