package app.splitevenly.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether receipts may be sent to Claude AI. `null` means never asked, so nothing may be sent yet.
 *
 * Kept in [SecureStorage] on purpose: sign-out clears it, so the next person to sign in on this device answers
 * for themselves. (The analytics choice does the opposite, because there a cleared answer could turn tracking on.)
 */
class AiReceiptConsent(
    private val read: suspend () -> String?,
    private val write: suspend (String) -> Unit,
) {
    constructor(storage: SecureStorage) : this({ storage.getString(KEY) }, { storage.putString(KEY, it) })

    private val _choice = MutableStateFlow<Boolean?>(null)
    val choice: StateFlow<Boolean?> = _choice.asStateFlow()

    /** Re-reads the stored answer. Call before acting on [choice]: a sign-out clears storage without telling us. */
    suspend fun load(): Boolean? {
        _choice.value = read()?.toBooleanStrictOrNull()
        return _choice.value
    }

    suspend fun set(allowed: Boolean) {
        _choice.value = allowed
        write(allowed.toString())
    }

    private companion object {
        const val KEY = "ai_receipt_reading_allowed"
    }
}
