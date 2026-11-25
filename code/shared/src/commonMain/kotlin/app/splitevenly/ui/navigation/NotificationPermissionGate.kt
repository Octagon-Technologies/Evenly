package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.splitevenly.platform.AppForeground
import app.splitevenly.platform.NotificationPermission
import app.splitevenly.platform.NotificationPermissionStatus
import app.splitevenly.platform.UrlOpener
import app.splitevenly.ui.components.NotificationPermissionSheet
import app.splitevenly.ui.components.NotificationPromptKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * The gate a notification toggle goes through before it may turn on (`design/brainstorm/notification-permission.html`).
 *
 * Never-asked opens the explainer, and only its Continue spends the OS's single prompt. Refused opens the
 * recovery, which sends the user to Evenly's notification page in system settings. Granted (and Android
 * 12 or older, which has no prompt) turns the toggle on with no UI. Same shape as [CameraPermissionGate].
 */
@Stable
class NotificationPermissionGate internal constructor(
    private val permission: NotificationPermission,
    private val urls: UrlOpener,
    private val scope: CoroutineScope,
) {
    internal var showing by mutableStateOf<NotificationPromptKind?>(null)
        private set
    internal var settingsFailed by mutableStateOf(false)
        private set

    private var pending: (() -> Unit)? = null

    /** Runs [onAllowed] once the OS lets us post, asking (or explaining the way back) first if it doesn't. */
    fun turnOn(onAllowed: () -> Unit) {
        scope.launch {
            when (permission.status()) {
                NotificationPermissionStatus.Granted, NotificationPermissionStatus.NotApplicable -> onAllowed()
                NotificationPermissionStatus.NotDetermined -> open(NotificationPromptKind.Primer, onAllowed)
                NotificationPermissionStatus.Denied -> open(NotificationPromptKind.Blocked, onAllowed)
            }
        }
    }

    private fun open(kind: NotificationPromptKind, onAllowed: () -> Unit) {
        pending = onAllowed
        settingsFailed = false
        showing = kind
    }

    internal fun continueToPrompt() {
        val onAllowed = pending
        scope.launch {
            val granted = permission.request()
            dismiss()
            // A refusal closes the sheet and the toggle stays off. The way back is offered the next time
            // they reach for a toggle themselves, not on the spot.
            if (granted) onAllowed?.invoke()
        }
    }

    internal fun openSettings() {
        // The sheet stays up: on return the foreground watcher re-checks and turns the toggle on.
        settingsFailed = !urls.openNotificationSettings()
    }

    internal fun dismiss() {
        showing = null
        settingsFailed = false
        pending = null
    }

    internal fun recheckAfterSettings() {
        val onAllowed = pending
        scope.launch {
            if (permission.status() == NotificationPermissionStatus.Granted) {
                dismiss()
                onAllowed?.invoke()
            }
        }
    }
}

/** The gate's state. Pair it with [NotificationPermissionGateHost] emitted last in the same route. */
@Composable
fun rememberNotificationPermissionGate(): NotificationPermissionGate {
    val permission = koinInject<NotificationPermission>()
    val urls = koinInject<UrlOpener>()
    val scope = rememberCoroutineScope()
    return remember(permission, urls, scope) { NotificationPermissionGate(permission, urls, scope) }
}

/** Renders whichever half of the gate is open. Emit last in the route, so it lands over the screen. */
@Composable
fun NotificationPermissionGateHost(gate: NotificationPermissionGate) {
    val foreground = koinInject<AppForeground>()
    LaunchedEffect(gate.showing) {
        if (gate.showing == NotificationPromptKind.Blocked) {
            // The flow is already true when the sheet opens, so wait for a leave and then the return.
            foreground.state.first { !it }
            foreground.state.first { it }
            gate.recheckAfterSettings()
        }
    }
    gate.showing?.let { kind ->
        NotificationPermissionSheet(
            kind = kind,
            onContinue = gate::continueToPrompt,
            onOpenSettings = gate::openSettings,
            onDismiss = gate::dismiss,
            settingsFailed = gate.settingsFailed,
        )
    }
}
