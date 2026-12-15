package app.splitevenly.domain.people

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Who is paid up, in what order, and what their history keeps (N5, N6). */
class PaidUpPeopleTest {
    private val me = "me"
    private val today = LocalDate.parse("2026-12-15")

    private fun line(
        debtor: String,
        creditor: String,
        remaining: Long,
        owed: Long = remaining,
        group: String = "lisbon",
        date: String = "2026-11-20",
        id: String = "$group-$debtor-$creditor-$date",
    ) = PeopleLine(group, group, "💸", false, id, "Dinner", date, "USD", debtor, creditor, remaining, owed)

    private fun payment(
        from: String,
        to: String,
        day: String,
        amount: Long = 1000,
        group: String = "lisbon",
    ) = PeoplePayment(group, from, to, "USD", amount, LocalDate.parse(day).toEpochDays().toLong() * 86_400_000L, day)

    private fun people(
        lines: List<PeopleLine>,
        payments: List<PeoplePayment> = emptyList(),
        scope: PeopleScope = PeopleScope.All,
    ): PeopleSummary {
        val ids = lines.flatMap { l -> listOf(l.debtorUserId, l.creditorUserId).map { it to l.groupId } }.distinct()
        val roster = ids.map { (id, g) -> RosterEntry(g, g, "💸", id, id, isPlaceholder = false) }
        return buildPeople(me, lines, roster, emptyList(), scope = scope, payments = payments, today = today)
    }

    @Test
    fun newestPaymentComesFirst() {
        val lines = listOf("ann", "bea", "cyn").map { line(it, me, remaining = 0, owed = 1000) }
        val payments = listOf(payment("ann", me, "2026-12-01"), payment("cyn", me, "2026-12-10"), payment("bea", me, "2026-12-05"))
        val summary = people(lines, payments)
        assertEquals(listOf("cyn", "bea", "ann"), summary.settled.map { it.name })
        assertTrue(summary.settledEarlier.isEmpty())
    }

    @Test
    fun paidUpOverThirtyDaysAgoFoldsAway() {
        val lines = listOf("ann", "bea", "cyn").map { line(it, me, remaining = 0, owed = 1000, date = "2026-09-01") }
        val payments = listOf(payment("ann", me, "2026-11-15"), payment("bea", me, "2026-11-14"), payment("cyn", me, "2026-12-10"))
        val summary = people(lines, payments)
        assertEquals(listOf("cyn", "ann"), summary.settledRecently.map { it.name })
        assertEquals(listOf("bea"), summary.settledEarlier.map { it.name })
    }

    @Test
    fun historyKeepsPaidExpensesAtWhatWasOwed() {
        val summary =
            people(
                listOf(
                    line("ann", me, remaining = 0, owed = 8000, date = "2026-11-20"),
                    line(me, "ann", remaining = 0, owed = 1500, date = "2026-11-22"),
                ),
                listOf(payment("ann", me, "2026-12-02", amount = 6500)),
            )
        val ann = summary.settled.single()
        assertEquals(listOf(1500L to true, 8000L to false), ann.paidExpenses.map { it.amountSubunits to it.youOwe })
        assertTrue(ann.paidExpenses.all { it.paid })
        assertEquals(6500L, ann.lastPayment?.amountSubunits)
        assertFalse(ann.isEven)
    }

    @Test
    fun aNettedPaymentShowsTheCashNotItsLargestRow() {
        val lines = listOf(line("ann", me, remaining = 0, owed = 2000), line(me, "ann", remaining = 0, owed = 5200))
        val rows = listOf(payment("ann", me, "2026-12-02", amount = 2000), payment(me, "ann", "2026-12-02", amount = 5200))
        val ann = people(lines, rows.map { it.copy(linkId = "L") }).settled.single()
        assertEquals(3200L, ann.lastPayment?.amountSubunits)
        assertEquals(me, ann.lastPayment?.fromUserId)
    }

    @Test
    fun openExpensesThatCancelOutAreEvenNotPaid() {
        val ann = people(listOf(line("ann", me, 2000), line(me, "ann", 2000, date = "2026-11-21"))).settled.single()
        assertTrue(ann.isEven)
        assertTrue(ann.paidExpenses.isEmpty())
        assertNull(ann.lastPayment)
    }

    @Test
    fun aPartlyPaidExpenseIsStillOwedNotHistory() {
        val ann = people(listOf(line("ann", me, remaining = 400, owed = 1000))).owing.single()
        assertEquals(400L, ann.expenses.single().amountSubunits)
        assertTrue(ann.paidExpenses.isEmpty())
    }

    @Test
    fun theLastPaymentFollowsTheGroupFilter() {
        val lines = listOf(line("ann", me, 0, 1000, group = "lisbon"), line("ann", me, 0, 1000, group = "flat"))
        val payments = listOf(payment("ann", me, "2026-12-01", group = "lisbon"), payment("ann", me, "2026-12-10", group = "flat"))
        val lisbon = people(lines, payments, PeopleScope.Group("lisbon"))
        assertEquals("2026-12-01", lisbon.settled.single().lastPayment?.day)
        assertEquals(
            "2026-12-10",
            people(lines, payments)
                .settled
                .single()
                .lastPayment
                ?.day,
        )
    }
}
