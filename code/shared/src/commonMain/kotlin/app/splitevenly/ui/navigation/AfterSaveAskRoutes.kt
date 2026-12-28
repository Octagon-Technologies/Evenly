@file:Suppress("FunctionNaming") // Composables are PascalCase, as everywhere else in ui/.

package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import app.splitevenly.core.error.AppResult
import app.splitevenly.domain.auth.NotificationPrefs
import app.splitevenly.domain.auth.UserProfile
import app.splitevenly.domain.repository.ProfileRepository
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.platform.NotificationPermission
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.components.NotificationPermissionSheet
import app.splitevenly.ui.components.NotificationPromptKind
import app.splitevenly.ui.screen.expense.HandleAskUi
import app.splitevenly.ui.screen.expense.PaymentHandleAskSheet
import app.splitevenly.ui.screen.expense.shouldAskNotifications
import app.splitevenly.ui.screen.expense.shouldShowHandleAsk
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal sealed interface AfterSaveSheet {
    data class Handle(val ask: HandleAskUi) : AfterSaveSheet

    data object Notifications : AfterSaveSheet
}

/**
 * Hand-off from saving a new expense to whichever screen the user settles on. The editor is gone by the
 * time a sheet shows, so it posts here, like [RootTabRequest]. Process death drops it, which is fine for a nudge.
 */
internal object AfterSaveAskRequest {
    val pending = MutableStateFlow<HandleAskUi?>(null)

    // The open sheet lives here, not in `remember`, so an Android rotation doesn't drop it.
    val showing = MutableStateFlow<AfterSaveSheet?>(null)
}

/** Device-local: "Never show again" was tapped on the payment handle ask. */
const val HANDLE_ASK_NEVER_KEY = "payment_handle_ask_never"

/** Device-local: the notification ask was answered, so it never comes back on its own. */
const val NOTIFICATION_ASK_ANSWERED_KEY = "notification_ask_answered"

// Lets the pop animation finish, and skips a landing screen that is only passed through on the way to sharing.
private const val SETTLE_MS = 400L

/**
 * Where the asks may land. An itemized or quick split save goes on to assigning or sharing first, and a
 * sheet there would interrupt the job in hand, so the ask waits for the bill, the group or Home.
 */
private fun NavDestination.isAfterSaveLanding() =
    hasRoute<Route.GroupHome>() || hasRoute<Route.ExpenseDetail>() || hasRoute<Route.Home>()

/**
 * The asks that follow a new expense: a payment handle (every time until one is saved or "Never show
 * again"), then, once, notifications. Emit over the NavHost.
 */
@Composable
internal fun AfterSaveAskHost(destination: NavDestination?) {
    val profiles = koinInject<ProfileRepository>()
    val storage = koinInject<SecureStorage>()
    val permission = koinInject<NotificationPermission>()
    val scope = rememberCoroutineScope()
    val pending by AfterSaveAskRequest.pending.collectAsStateWithLifecycle()
    val showing by AfterSaveAskRequest.showing.collectAsStateWithLifecycle()
    val landed = destination?.isAfterSaveLanding() == true

    suspend fun notificationsSheet(profile: UserProfile?): AfterSaveSheet? =
        AfterSaveSheet.Notifications.takeIf {
            profile != null &&
                shouldAskNotifications(
                    answered = storage.contains(NOTIFICATION_ASK_ANSWERED_KEY),
                    status = permission.status(),
                    prefs = profile.notifications,
                )
        }

    LaunchedEffect(pending, landed) {
        val ask = pending ?: return@LaunchedEffect
        if (!landed) return@LaunchedEffect
        delay(SETTLE_MS)
        val profile = profiles.observeProfile().first()
        val next =
            if (profile != null && shouldShowHandleAsk(profile.paymentHandles, storage.contains(HANDLE_ASK_NEVER_KEY))) {
                AfterSaveSheet.Handle(ask)
            } else {
                notificationsSheet(profile)
            }
        // Cleared last: clearing restarts this effect, which would cancel the reads above.
        AfterSaveAskRequest.showing.value = next
        AfterSaveAskRequest.pending.value = null
    }

    when (val sheet = showing) {
        is AfterSaveSheet.Handle ->
            PaymentHandleAskSheet(
                ask = sheet.ask,
                onSave = { app, handle -> profiles.saveFirstHandle(app, handle) },
                onNeverAgain = { scope.launch { storage.putString(HANDLE_ASK_NEVER_KEY, "1") } },
                onDismiss = {
                    AfterSaveAskRequest.showing.value = null
                    scope.launch {
                        val next = notificationsSheet(profiles.observeProfile().first())
                        if (AfterSaveAskRequest.showing.value == null) AfterSaveAskRequest.showing.value = next
                    }
                },
            )

        AfterSaveSheet.Notifications -> NotificationAsk(profiles, storage, permission)

        null -> Unit
    }
}

/**
 * The one unprompted notification ask. Only Continue reaches the OS prompt. Unlike the Settings gate, a
 * refusal ends it here: a recovery sheet straight after "Don't Allow" would argue with the answer.
 */
@Composable
private fun NotificationAsk(
    profiles: ProfileRepository,
    storage: SecureStorage,
    permission: NotificationPermission,
) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }

    suspend fun finish() {
        withContext(NonCancellable) { storage.putString(NOTIFICATION_ASK_ANSWERED_KEY, "1") }
        AfterSaveAskRequest.showing.value = null
    }

    NotificationPermissionSheet(
        kind = NotificationPromptKind.Primer,
        onContinue = {
            if (!asking) {
                asking = true
                scope.launch {
                    if (permission.request()) {
                        profiles.updateNotificationPrefs(NotificationPrefs(newExpenses = true, payments = true))
                    }
                    finish()
                }
            }
        },
        onOpenSettings = {},
        onDismiss = { scope.launch { finish() } },
    )
}

private suspend fun ProfileRepository.saveFirstHandle(
    app: PaymentApp,
    handle: String,
): Boolean =
    // Leaving the screen mid-save must not land the handle without its default app.
    withContext(NonCancellable) {
        // updatePaymentHandles writes the whole set, so merge rather than overwrite.
        val current = observeProfile().first()?.paymentHandles.orEmpty()
        updatePaymentHandles(current + (app to handle)) is AppResult.Ok &&
            // The first handle is the default friends see on the settle screen.
            updatePreferredPaymentApp(app) is AppResult.Ok
    }
