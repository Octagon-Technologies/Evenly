package app.splitevenly.ui.screen.expense

import kotlin.test.Test
import kotlin.test.assertEquals

class PaymentsInTheWayTest {
    private val andrew = SheetPersonUi("a", "Andrew", false)
    private val kevin = SheetPersonUi("k", "Kevin", false)
    private val mia = SheetPersonUi("m", "Mia", false)
    private val sam = SheetPersonUi("s", "Sam", false)

    private fun paid(from: SheetPersonUi, to: SheetPersonUi = andrew) = PaymentInTheWayUi(from, to, 1400, "USD", "Dec 20", "Venmo", emptyList())

    private fun sheet(vararg payments: PaymentInTheWayUi, payer: SheetPersonUi? = sam, currency: String? = null) =
        PaymentsInTheWayUi(emptySet(), payments.toList(), payer, currency)

    @Test
    fun onePayment() {
        val s = sheet(paid(kevin))
        assertEquals("Change who paid to Sam?", s.title)
        assertEquals("Kevin already paid Andrew for this. Remove that payment, and Kevin will owe Sam instead.", s.body)
        assertEquals("Remove payment and save", s.confirmLabel)
    }

    @Test
    fun severalPeopleAndSeveralFromOne() {
        val s = sheet(paid(kevin), paid(mia))
        assertEquals("2 people already paid Andrew for this. Remove their payments, and they'll owe Sam instead.", s.body)
        assertEquals("Remove 2 payments and save", s.confirmLabel)
        assertEquals("Kevin already paid Andrew for this. Remove those payments, and Kevin will owe Sam instead.", sheet(paid(kevin), paid(kevin)).body)
    }

    @Test
    fun theViewerIsYou() {
        val me = kevin.copy(isMe = true)
        assertEquals("You already paid Andrew for this. Remove that payment, and you'll owe Sam instead.", sheet(paid(me)).body)
        val s = sheet(paid(mia, to = andrew.copy(isMe = true)), payer = me)
        assertEquals("Change who paid to you?", s.title)
        assertEquals("Mia already paid you for this. Remove that payment, and Mia will owe you instead.", s.body)
    }

    @Test
    fun theNewPayerIsNeverToldTheyOweThemselves() {
        assertEquals("Sam already paid Andrew for this. Remove that payment to change who paid.", sheet(paid(sam)).body)
        assertEquals("2 people already paid Andrew for this. Remove their payments to change who paid.", sheet(paid(sam), paid(mia)).body)
    }

    @Test
    fun currency() {
        val s = sheet(paid(kevin), payer = null, currency = "EUR")
        assertEquals("Change the currency to EUR?", s.title)
        assertEquals("Kevin already paid Andrew for this. Remove that payment, and Kevin will owe in EUR instead.", s.body)
    }

    @Test
    fun otherBillsAreNamed() {
        assertEquals(null, alsoPaidFor(emptyList()))
        assertEquals("Also paid for Uber. That will be unpaid again.", alsoPaidFor(listOf("Uber")))
        assertEquals("Also paid for Uber and Groceries. Those will be unpaid again.", alsoPaidFor(listOf("Uber", "Groceries")))
        assertEquals("Also paid for A, B and 2 more. Those will be unpaid again.", alsoPaidFor(listOf("A", "B", "C", "D")))
    }
}
