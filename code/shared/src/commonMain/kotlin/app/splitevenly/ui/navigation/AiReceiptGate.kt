package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.splitevenly.platform.AiReceiptConsent
import app.splitevenly.platform.PickSource
import app.splitevenly.platform.UrlOpener
import app.splitevenly.ui.components.AiReceiptAsk
import app.splitevenly.ui.components.AiReceiptSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Asks once before a receipt may go to Claude AI (App Review 5.1.2(i)). This only asks; [ReceiptQuickRead]
 * checks the answer itself before sending, so a route that forgets the gate attaches the photo unread.
 */
@Stable
class AiReceiptGate internal constructor(
    private val consent: AiReceiptConsent,
    private val scope: CoroutineScope,
) {
    internal var showing by mutableStateOf<AiReceiptAsk?>(null)
        private set
    private var pending: ((Boolean) -> Unit)? = null

    /** Either answer goes on to [next]: a refusal still adds the photo. Closing the sheet does nothing. */
    fun wrap(next: (PickSource) -> Unit): (PickSource) -> Unit = { source ->
        scope.launch {
            if (consent.load() != null) next(source) else open(AiReceiptAsk.NewPhoto) { next(source) }
        }
    }

    /** For a photo added without AI: [read] runs only on a yes. */
    fun readAttached(read: () -> Unit) {
        scope.launch {
            if (consent.load() == true) read() else open(AiReceiptAsk.AttachedPhoto) { allowed -> if (allowed) read() }
        }
    }

    private fun open(ask: AiReceiptAsk, next: (Boolean) -> Unit) {
        pending = next
        showing = ask
    }

    /** [allowed] is null when the sheet was closed without an answer. */
    internal fun closed(allowed: Boolean?) {
        val next = pending
        pending = null
        showing = null
        if (allowed == null) return
        scope.launch {
            consent.set(allowed)
            next?.invoke(allowed)
        }
    }
}

@Composable
fun rememberAiReceiptGate(consent: AiReceiptConsent): AiReceiptGate {
    val scope = rememberCoroutineScope()
    return remember(consent, scope) { AiReceiptGate(consent, scope) }
}

/** Emit last in the route, so the sheet lands over the screen. */
@Composable
fun AiReceiptGateHost(gate: AiReceiptGate) {
    val urls = koinInject<UrlOpener>()
    gate.showing?.let { ask ->
        AiReceiptSheet(ask, onPrivacy = { urls.open("https://split-evenly.app/privacy") }, onClosed = gate::closed)
    }
}
