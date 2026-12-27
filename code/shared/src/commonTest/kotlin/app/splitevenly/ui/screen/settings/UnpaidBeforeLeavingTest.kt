package app.splitevenly.ui.screen.settings

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Debt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The line the leave confirm shows when the person leaving still owes money. */
class UnpaidBeforeLeavingTest {
    private val me = UserId("me")
    private val names = mapOf(UserId("bob") to "bob", UserId("ann") to "Ann")

    private fun owe(
        to: String,
        amount: Long,
        currency: String = "USD",
    ) = Debt(me, UserId(to), currency, amount)

    private fun line(vararg debts: Debt) = unpaidBeforeLeaving(debts.toList(), me) { names[it] }

    @Test
    fun nothing_owed_says_nothing() {
        assertNull(line())
        assertNull(line(Debt(UserId("bob"), me, "USD", 900)))
        assertNull(line(Debt(UserId("bob"), UserId("ann"), "USD", 900)))
    }

    @Test
    fun names_one_or_two_people() {
        assertEquals("You still owe Bob $9.00", line(owe("bob", 900)))
        assertEquals("You still owe Bob $9.00 and Ann $1.50", line(owe("bob", 900), owe("ann", 150)))
    }

    @Test
    fun counts_people_beyond_two() {
        assertEquals("You still owe money to 3 people", line(owe("bob", 900), owe("ann", 150), owe("cy", 100)))
    }

    @Test
    fun two_currencies_to_one_person_stay_one_person() {
        assertEquals("You still owe Bob $9.00 + €5.00", line(owe("bob", 900), owe("bob", 500, "EUR")))
    }

    @Test
    fun someone_who_already_left_has_no_name() {
        assertEquals("You still owe someone $1.00", line(owe("gone", 100)))
    }
}
