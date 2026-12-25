package app.splitevenly.platform

import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.UIKit.UIPasteboard
import platform.UIKit.UIPasteboardDetectionPatternNumber

/** `changeCount` and pattern detection don't raise the "Allow Paste" alert; reading the string does. */
actual class CodeClipboard {
    actual fun version(): Long = UIPasteboard.generalPasteboard.changeCount

    actual suspend fun mayHoldCode(): Boolean =
        suspendCancellableCoroutine { done ->
            UIPasteboard.generalPasteboard.detectPatternsForPatterns(setOf(UIPasteboardDetectionPatternNumber)) { found, _ ->
                done.resume(found?.contains(UIPasteboardDetectionPatternNumber) == true)
            }
        }
}
