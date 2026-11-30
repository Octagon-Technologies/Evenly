package app.splitevenly.ui.screen.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmailOtpTest {
    @Test
    fun acceptsBothLocalAndHostedCodeLengthsWithoutTruncatingTheHostedCode() {
        assertEquals("12345678", normalizeEmailOtp("Code: 1234 5678"))
        assertTrue(isEmailOtpComplete(normalizeEmailOtp("123 456")))
        assertTrue(isEmailOtpComplete(normalizeEmailOtp("1234 5678")))
        assertFalse(isEmailOtpComplete(normalizeEmailOtp("12345")))
    }
}
