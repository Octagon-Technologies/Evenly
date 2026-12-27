package app.splitevenly.domain.expense

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BillLinkParseTest {
    private val token = "AbCdEf0123456789AbCdEf"

    @Test
    fun findsTheTokenInEveryBillLinkPeopleCopy() {
        listOf(
            "https://split-evenly.app/b/$token",
            "https://www.split-evenly.app/s/$token",
            "split-evenly.app/b/$token?from=group",
            "splitevenly://s/$token",
            "Pick what you had on Ramen night: https://split-evenly.app/b/$token",
            "Your share of Dinner: https://split-evenly.app/s/$token\n",
        ).forEach { assertEquals(token, billTokenFrom(it), it) }
    }

    @Test
    fun ignoresInvitesAndOtherSites() {
        assertNull(billTokenFrom("https://split-evenly.app/j/01a16973-8c78-7001-9dd8-3bdbc21b7339"))
        assertNull(billTokenFrom("https://evil.example/b/$token"))
        assertNull(billTokenFrom(token))
    }
}
