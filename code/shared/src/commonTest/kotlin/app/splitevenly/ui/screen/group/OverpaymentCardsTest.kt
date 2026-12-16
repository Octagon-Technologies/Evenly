package app.splitevenly.ui.screen.group

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.LoweredBill
import app.splitevenly.domain.balance.Overpayment
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.settlement.SettlementRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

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
        lowered: List<LoweredBill> = emptyList(),
    ) = listOf(Overpayment(me, cynthia, "USD", amount, repeated, lowered))

    @Test
    fun differentAmountsAreAnOverpaymentAndNeverADoublePayment() {
        val card = buildOverpayments(extra(8000), listOf(paid("a", 10000, 1)), members, me).single()
        assertEquals(OverpaymentUi.PaidExtra("cyn", "Cynthia", youPaid = true, extraText = "$80.00"), card)
    }

    @Test
    fun theSameAmountTwiceAsksUntilBothAreReal() {
        val card = assertIs<OverpaymentUi.Twice>(buildOverpayments(extra(2000, repeated = true), twoTwenties, members, me).single())
        assertEquals(listOf("b", "a"), card.payments.map { it.settlementId })
        // Still extra once it is confirmed, so it becomes the ordinary card.
        assertIs<OverpaymentUi.PaidExtra>(buildOverpayments(extra(2000, repeated = true), twoTwenties, members, me, setOf(card.key)).single())
    }

    @Test
    fun aLoweredShareNamesItsBillAndTheRestStaysSeparate() {
        val dinner = LoweredBill(ExpenseId("d"), "Dinner", owedSubunits = 1500, extraSubunits = 500)
        val cards = buildOverpayments(extra(800, lowered = listOf(dinner)), emptyList(), members, me)
        val share = assertIs<OverpaymentUi.ShareWentDown>(cards.first())
        assertEquals(listOf("$20.00", "$15.00", "$5.00"), listOf(share.paidText, share.owesText, share.extraText))
        assertEquals("$3.00", assertIs<OverpaymentUi.PaidExtra>(cards.last()).extraText)
    }

    @Test
    fun onceLaterBillsUsedSomeOfItTheBillIsNoLongerBlamed() {
        val dinner = LoweredBill(ExpenseId("d"), "Dinner", owedSubunits = 1500, extraSubunits = 500)
        assertEquals("$2.00", assertIs<OverpaymentUi.PaidExtra>(buildOverpayments(extra(200, lowered = listOf(dinner)), emptyList(), members, me).single()).extraText)
    }
}
