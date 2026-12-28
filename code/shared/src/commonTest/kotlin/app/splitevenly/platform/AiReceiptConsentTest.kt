package app.splitevenly.platform

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AiReceiptConsentTest {
    private var stored: String? = null
    private val consent = AiReceiptConsent(read = { stored }, write = { stored = it })

    @Test
    fun nothingIsAllowedUntilAnswered() = runTest {
        assertNull(consent.load())
        consent.set(false)
        assertEquals(false, consent.load())
        consent.set(true)
        assertEquals(true, consent.load())
    }

    @Test
    fun signOutClearingStorageMeansAskingAgain() = runTest {
        consent.set(true)
        stored = null
        assertNull(consent.load())
        assertNull(consent.choice.value)
    }
}
