package app.splitevenly.ui.screen.group

import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Overpayment
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.settlement.SettlementRecord
import kotlin.test.Test
import kotlin.test.assertEquals

class OverpaymentCardsTest {
    private val me = UserId("me")
    private val cynthia = UserId("cyn")
    private val members = listOf(Member(cynthia, "cynthia", isPlaceholder = false, isAdmin = false, joinedAt = 0))

    private fun paid(
        id: String,
        amount: Long,
        at: Long,
    ) = SettlementRecord(SettlementId(id), GroupId("g"), me, cynthia, "USD", amount, at, notes = null, createdBy = me)

    private val twoTwenties = listOf(paid("a", 2000, 1), paid("b", 2000, 2), paid("older", 900, 0))

    private fun extra(
        amount: Long,
        repeated: Boolean = false,
        lowered: Long = 0,
    ) = listOf(Overpayment(me, cynthia, "USD", amount, repeated, lowered))

    @Test
    fun ordinaryExtraHasNoCardInBalances() {
        assertEquals(emptyList(), buildDoublePayments(extra(8000), listOf(paid("a", 10000, 1)), members, me))
    }

    @Test
    fun theSameAmountTwiceAsksUntilItIsApproved() {
        val card = buildDoublePayments(extra(2000, repeated = true), twoTwenties, members, me).single()
        assertEquals(listOf("b", "a"), card.payments.map { it.settlementId })
        assertEquals(emptyList(), buildDoublePayments(extra(2000, repeated = true), twoTwenties, members, me, setOf(card.key)))
    }

    @Test
    fun aLoweredShareIsNotBlamedOnThePayments() {
        assertEquals("$3.00", buildDoublePayments(extra(800, true, lowered = 500), twoTwenties, members, me).single().extraText)
        assertEquals(emptyList(), buildDoublePayments(extra(500, true, lowered = 500), twoTwenties, members, me))
        // Later bills used some of it, so the lowered share's own figure no longer applies.
        assertEquals("$2.00", buildDoublePayments(extra(200, true, lowered = 500), twoTwenties, members, me).single().extraText)
    }

    private fun person(
        name: String,
        vararg lines: PersonExpense,
    ) = Person(
        key = name,
        name = name,
        hasAccount = false,
        memberIds = setOf(name),
        groupIds = setOf("g"),
        otherNames = emptyList(),
        groups = emptyList(),
        expenses = lines.filterNot { it.youOwe },
        sameNameMatches = emptyList(),
        youOweExpenses = lines.filter { it.youOwe },
    )

    private fun line(
        amount: Long,
        youOwe: Boolean,
        isExtra: Boolean = true,
    ) = PersonExpense("e$amount", "g", "Time Mission", false, "t", "2026-12-05", "USD", amount, null, youOwe, isExtra = isExtra)

    @Test
    fun overpaidListsOnlyExtraAndWhatYouOweFirst() {
        val purity = person("purity", line(900, youOwe = false))
        val cynthiaOwed = person("cynthia", line(106, youOwe = true, isExtra = false), line(788, youOwe = true))
        val wilson = person("wilson", line(5985, youOwe = false, isExtra = false))
        assertEquals(
            listOf(
                OverpaidUi("cynthia", "Cynthia", youPaid = false, "USD", 788),
                OverpaidUi("purity", "Purity", youPaid = true, "USD", 900),
            ),
            buildOverpaid(listOf(purity, cynthiaOwed, wilson)),
        )
    }

    @Test
    fun theSummarySaysWhoPaid() {
        val c = OverpaidUi("c", "Cynthia", youPaid = false, "USD", 788)
        val k = OverpaidUi("k", "Kevin", youPaid = false, "USD", 500)
        val mine = OverpaidUi("p", "Purity", youPaid = true, "USD", 600)
        assertEquals("Cynthia paid you extra", overpaidSummary(listOf(c)))
        assertEquals("Cynthia paid you extra", overpaidSummary(listOf(c, c.copy(currency = "KES"))))
        assertEquals("2 people paid you extra", overpaidSummary(listOf(c, k)))
        assertEquals("You and Cynthia paid extra", overpaidSummary(listOf(c, mine)))
        assertEquals("You paid extra", overpaidSummary(listOf(mine)))
    }
}
