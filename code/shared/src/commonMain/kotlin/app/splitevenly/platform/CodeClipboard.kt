package app.splitevenly.platform

/**
 * Tells whether a sign-in code was copied since a given moment, without reading the clipboard. Reading it is
 * visible to the person (iOS asks "Allow Paste", Android 12+ shows a toast), so the caller only reads once
 * [mayHoldCode] says it is worth it.
 */
expect class CodeClipboard {
    /** Changes every time something new is copied. Where the OS can't say, it never changes. */
    fun version(): Long

    /** Whether the copied content could be a code, as far as the OS says without showing anything. */
    suspend fun mayHoldCode(): Boolean
}
