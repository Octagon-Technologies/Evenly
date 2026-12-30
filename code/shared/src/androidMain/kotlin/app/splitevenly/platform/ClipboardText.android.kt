package app.splitevenly.platform

import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

actual fun textClipEntry(text: String): ClipEntry = ClipEntry(ClipData.newPlainText("plain text", text))

actual suspend fun Clipboard.readText(): String? =
    getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
