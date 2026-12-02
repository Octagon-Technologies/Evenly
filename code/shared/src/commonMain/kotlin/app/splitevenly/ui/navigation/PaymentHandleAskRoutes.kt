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
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.repository.ProfileRepository
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.screen.expense.AddExpenseSubmit
import app.splitevenly.ui.screen.expense.HandleAskUi
import app.splitevenly.ui.screen.expense.PaymentHandleAskSheet
import app.splitevenly.ui.screen.expense.handleAskFor
import app.splitevenly.ui.screen.expense.shouldShowHandleAsk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Hand-off from the add-expense save to the group screen it pops back to. The editor is gone by the time
 * the sheet shows, so it posts here, like [RootTabRequest]. Process death drops it, which is fine for a nudge.
 */
internal object PaymentHandleAskRequest {
    val pending = MutableStateFlow<HandleAskUi?>(null)
}

/** Posts the ask for a just-saved expense; a no-op when the user didn't pay or nobody owes them. */
internal fun postPaymentHandleAsk(
    meUserId: String,
    submit: AddExpenseSubmit,
    members: List<Member>,
) {
    PaymentHandleAskRequest.pending.value =
        handleAskFor(
            meUserId = meUserId,
            payerUserId = submit.payerUserId,
            title = submit.title,
            currency = submit.currency,
            shares = submit.shares.map { it.userId to it.owedSubunits },
            nameOf = { id -> members.firstOrNull { it.userId.value == id }?.displayName },
            hasApp = { id -> members.firstOrNull { it.userId.value == id }?.isPlaceholder != true },
        )
}

/** Device-local count of how many times the ask has been shown. Any answer counts as a showing. */
const val HANDLE_ASK_SHOWN_KEY = "payment_handle_ask_shown"

/**
 * Shows [PaymentHandleAskSheet] over the group screen when a save posted an ask and the user still has no
 * payment handle. Replaces the old onboarding step: the ask lands when someone actually owes the user.
 */
@Composable
fun PaymentHandleAskHost() {
    val profiles = koinInject<ProfileRepository>()
    val storage = koinInject<SecureStorage>()
    val scope = rememberCoroutineScope()
    val pending by PaymentHandleAskRequest.pending.collectAsStateWithLifecycle()
    var showing by remember { mutableStateOf<HandleAskUi?>(null) }

    LaunchedEffect(pending) {
        val ask = pending ?: return@LaunchedEffect
        PaymentHandleAskRequest.pending.value = null
        val profile = profiles.observeProfile().first() ?: return@LaunchedEffect
        val shown = storage.getString(HANDLE_ASK_SHOWN_KEY)?.toIntOrNull() ?: 0
        if (shouldShowHandleAsk(profile.paymentHandles, shown)) {
            storage.putString(HANDLE_ASK_SHOWN_KEY, (shown + 1).toString())
            showing = ask
        }
    }

    showing?.let { ask ->
        PaymentHandleAskSheet(
            ask = ask,
            onSave = { app: PaymentApp, handle: String ->
                scope.launch {
                    // updatePaymentHandles writes the whole set, so merge rather than overwrite.
                    val current =
                        profiles
                            .observeProfile()
                            .first()
                            ?.paymentHandles
                            .orEmpty()
                    profiles.updatePaymentHandles(current + (app to handle))
                    // The first handle is the default friends see on the settle screen.
                    profiles.updatePreferredPaymentApp(app)
                }
            },
            onDismiss = { showing = null },
        )
    }
}
