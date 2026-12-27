package app.splitevenly.ui.screen.expense

import app.splitevenly.domain.auth.NotificationPrefs
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.platform.NotificationPermissionStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaymentHandleAskTest {
    private val names = mapOf("me" to "Andrew", "m" to "maya", "j" to "Jo", "s" to "Sam", "k" to "Kim")
    private val dollars = { subunits: Long -> "$" + (subunits / 100) }

    private fun ask(
        payer: String = "me",
        shares: List<Pair<String, Long>>,
    ) = handleAskFor("me", payer, "Groceries", "USD", shares, nameOf = { names[it] })

    @Test
    fun namesNobodyWhenNobodyOwesTheUser() {
        val friendPaid = ask(payer = "m", shares = listOf("me" to 3200L, "m" to 3200L, "j" to 3200L))
        val solo = ask(shares = listOf("me" to 9600L, "m" to 0L))
        listOf(friendPaid, solo).forEach {
            assertEquals(emptyList(), it.debtors)
            assertNull(it.previewDebtor)
            assertNull(handleAskSummary(it, dollars))
        }
    }

    @Test
    fun debtorsExcludeThePayerAndCapitalizeNames() {
        val a = ask(shares = listOf("me" to 3200L, "m" to 3200L, "j" to 3200L))
        assertEquals(listOf("Maya", "Jo"), a.debtors.map { it.name })
    }

    @Test
    fun summaryForOneTwoThreeAndManyDebtors() {
        assertEquals("Maya owes you $32", handleAskSummary(ask(shares = listOf("m" to 3200L)), dollars))
        assertEquals(
            "Maya and Jo owe you $32 each",
            handleAskSummary(ask(shares = listOf("m" to 3200L, "j" to 3200L)), dollars),
        )
        assertEquals(
            "Maya, Jo and Sam owe you $32 each",
            handleAskSummary(ask(shares = listOf("m" to 3200L, "j" to 3200L, "s" to 3200L)), dollars),
        )
        assertEquals(
            "Maya, Jo and 2 others owe you $32 each",
            handleAskSummary(ask(shares = listOf("m" to 3200L, "j" to 3200L, "s" to 3200L, "k" to 3200L)), dollars),
        )
    }

    @Test
    fun unequalSharesSayTheTotal() {
        assertEquals(
            "Maya and Jo owe you $50",
            handleAskSummary(ask(shares = listOf("m" to 2000L, "j" to 3000L)), dollars),
        )
    }

    @Test
    fun showsUntilThereIsAHandleOrNeverAgain() {
        assertTrue(shouldShowHandleAsk(emptyMap(), neverAgain = false))
        assertTrue(shouldShowHandleAsk(mapOf(PaymentApp.VENMO to " "), neverAgain = false))
        assertFalse(shouldShowHandleAsk(emptyMap(), neverAgain = true))
        assertFalse(shouldShowHandleAsk(mapOf(PaymentApp.ZELLE to "a@b.com"), neverAgain = false))
    }

    @Test
    fun offersNotificationsOnceAndNeverAfterARefusal() {
        val off = NotificationPrefs()
        val on = NotificationPrefs(newExpenses = true, payments = true)
        assertTrue(shouldAskNotifications(answered = false, NotificationPermissionStatus.NotDetermined, off))
        // An old row can say "on" without the OS ever having been asked.
        assertTrue(shouldAskNotifications(answered = false, NotificationPermissionStatus.NotDetermined, on))
        // Android 12 and older: allowed by the OS, never opted in here.
        assertTrue(shouldAskNotifications(answered = false, NotificationPermissionStatus.Granted, off))
        assertFalse(shouldAskNotifications(answered = false, NotificationPermissionStatus.Granted, on))
        assertFalse(shouldAskNotifications(answered = false, NotificationPermissionStatus.Denied, off))
        assertFalse(shouldAskNotifications(answered = true, NotificationPermissionStatus.NotDetermined, off))
    }

    @Test
    fun previewNamesSomeoneWithTheAppWhenThereIsOne() {
        val a = handleAskFor("me", "me", "Tacos", "USD", listOf("m" to 1000L, "j" to 1000L), { names[it] }) { it == "j" }
        assertEquals("Jo", a.previewDebtor?.name)
        val none = handleAskFor("me", "me", "Tacos", "USD", listOf("m" to 1000L), { names[it] }) { false }
        assertEquals("Maya", none.previewDebtor?.name)
    }
}
