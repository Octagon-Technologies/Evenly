package app.splitevenly.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnalyticsConsentTest {
    @Test
    fun opt_out_regions_default_on_without_a_prompt() {
        for (region in listOf("US", "GB", "KE", "ng")) {
            assertTrue(AnalyticsConsentPolicy.isEnabled(null, region), region)
            assertFalse(AnalyticsConsentPolicy.needsPrompt(null, region), region)
        }
    }

    @Test
    fun opt_in_regions_default_off_and_ask() {
        for (region in listOf("DE", "FR", "NO", "CA", "ie", null)) {
            assertFalse(AnalyticsConsentPolicy.isEnabled(null, region), "$region")
            assertTrue(AnalyticsConsentPolicy.needsPrompt(null, region), "$region")
        }
    }

    @Test
    fun a_stored_choice_wins_everywhere_and_ends_the_prompt() {
        for (region in listOf("US", "DE")) {
            assertTrue(AnalyticsConsentPolicy.isEnabled(true, region))
            assertFalse(AnalyticsConsentPolicy.isEnabled(false, region))
            assertFalse(AnalyticsConsentPolicy.needsPrompt(false, region))
        }
    }

    @Test
    fun set_persists_toggles_the_sdk_and_updates_state() {
        val store = FakeStore()
        val sdk = FakeAnalytics()
        val consent = AnalyticsConsent(sdk, store, region = "DE")
        assertEquals(AnalyticsConsent.State(enabled = false, needsPrompt = true), consent.state.value)

        consent.set(true)
        assertEquals(true, store.value)
        assertEquals(listOf(true), sdk.toggles)
        assertEquals(AnalyticsConsent.State(enabled = true, needsPrompt = false), consent.state.value)

        consent.set(false)
        assertEquals(false, store.value)
        assertEquals(listOf(true, false), sdk.toggles)
        assertFalse(consent.state.value.enabled)
    }

    private class FakeStore : AnalyticsConsent.ConsentStorage {
        var value: Boolean? = null

        override fun read() = value

        override fun write(granted: Boolean) {
            value = granted
        }
    }

    private class FakeAnalytics : EvAnalytics {
        val toggles = mutableListOf<Boolean>()

        override fun capture(
            event: String,
            properties: Map<String, Any>,
        ) = Unit

        override fun unlinkAccount(userId: String) = Unit

        override fun reset() = Unit

        override fun setEnabled(enabled: Boolean) {
            toggles += enabled
        }
    }
}
