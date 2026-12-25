package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.splitevenly.platform.CodeClipboard
import app.splitevenly.ui.screen.auth.codeIn
import org.koin.compose.koinInject

/**
 * Calls [onCode] when the person comes back to the app having copied a sign-in code. Only a copy made while
 * [active] counts, and each copy is read at most once, so declining the iOS paste alert is never asked again.
 */
@Suppress("DEPRECATION") // The common ClipboardManager reads text on both targets.
@Composable
internal fun CopiedCodeEffect(active: Boolean, onCode: (String) -> Unit) {
    val copied = koinInject<CodeClipboard>()
    val clipboard = LocalClipboardManager.current
    // Android refuses clipboard access until the window has focus, which arrives after resume.
    val focused = LocalWindowInfo.current.isWindowFocused
    val deliver by rememberUpdatedState(onCode)
    var resumes by remember { mutableIntStateOf(0) }
    var seen by remember { mutableLongStateOf(0L) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose { }
    }
    LaunchedEffect(active) { if (active) seen = copied.version() }
    LaunchedEffect(active, resumes, focused) {
        if (!active || !focused) return@LaunchedEffect
        val version = copied.version()
        if (version == seen) return@LaunchedEffect
        if (!copied.mayHoldCode()) return@LaunchedEffect
        seen = version
        codeIn(clipboard.getText()?.text.orEmpty())?.let { deliver(it) }
    }
}
