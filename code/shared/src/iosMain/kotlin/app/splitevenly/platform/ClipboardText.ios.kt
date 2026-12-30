@file:OptIn(ExperimentalComposeUiApi::class)

package app.splitevenly.platform

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

actual fun textClipEntry(text: String): ClipEntry = ClipEntry.withPlainText(text)

actual suspend fun Clipboard.readText(): String? = getClipEntry()?.getPlainText()
