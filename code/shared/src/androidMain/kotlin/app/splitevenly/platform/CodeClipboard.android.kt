package app.splitevenly.platform

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

/** The clip's description is readable without the "pasted from your clipboard" toast; its text is not. */
actual class CodeClipboard(context: Context) {
    private val clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)

    private val description: ClipDescription? get() = clipboard?.primaryClipDescription

    actual fun version(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) description?.timestamp ?: 0L else 0L

    actual suspend fun mayHoldCode(): Boolean = description?.hasMimeType("text/*") == true
}
