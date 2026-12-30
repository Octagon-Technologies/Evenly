package app.splitevenly.platform

import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard

/** Wraps [text] for the clipboard. Compose has no common way to build or read a [ClipEntry]. */
expect fun textClipEntry(text: String): ClipEntry

/** The copied text, or null when there is none. iOS may show its paste alert, so read only when needed. */
expect suspend fun Clipboard.readText(): String?

suspend fun Clipboard.copyText(text: String) = setClipEntry(textClipEntry(text))
