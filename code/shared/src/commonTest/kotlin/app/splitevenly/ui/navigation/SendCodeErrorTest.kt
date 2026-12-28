package app.splitevenly.ui.navigation

import app.splitevenly.core.error.AppError
import app.splitevenly.data.auth.emailSendError
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SendCodeErrorTest {
    private fun shown(failure: Throwable) = sendErrorMessage(emailSendError(failure))

    @Test
    fun aDroppedConnectionNeverBlamesTheAddress() {
        assertEquals("Couldn't send the code. Check your connection and try again.", shown(IOException("connection lost")))
    }

    @Test
    fun aRateLimitAsksForAWait() {
        assertEquals("Too many requests. Wait a minute, then try again.", shown(IllegalStateException("over_email_send_rate_limit")))
    }

    @Test
    fun onlyARefusedAddressIsBlamed() {
        val blamed = { status: Int -> "address" in sendErrorMessage(AppError.Backend(status, null, null)) }
        assertEquals(listOf(400, 422), listOf(400, 401, 403, 422, 500, 503).filter(blamed))
        assertFalse("address" in shown(IllegalStateException("surprise")))
    }
}
