package app.splitevenly.ui.screen.bill

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShareAudienceTest {
    @Test
    fun billShareRefusesGroupInvitesAndUnconfirmedTokens() {
        val link = ShareBillLinkState("Dinner", "https://split-evenly.app/b/a1b2", exists = true, revoked = false)
        assertFalse(link.copy(url = "https://split-evenly.app/j/friends").live)
        assertFalse(link.copy(qrReady = false).live)
        assertFalse(link.copy(revoked = true).live)
        assertFalse(link.copy(url = null).live)
        assertTrue(link.live)
        assertTrue(link.copy(url = "https://split-evenly.app/s/a1b2").live)
    }
}
