package app.splitevenly.ui.navigation

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.ui.components.EvPullToRefresh
import app.splitevenly.ui.components.EvTopBarHeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.TimeSource

/** A refresh that answers faster than this still shows its spinner this long, so it reads as done. */
private const val MIN_SPIN_MS = 400L

/** How long a failed refresh's message stays up. */
private const val FAILURE_MS = 3_000L

/** What a failed pull-to-refresh says, or null when it worked. Nothing on screen changed either way. */
fun refreshFailureText(result: AppResult<Unit>): String? =
    when ((result as? AppResult.Err)?.error) {
        null -> null
        is AppError.Network -> "Couldn't refresh. Check your connection and try again."
        else -> "Couldn't refresh. Try again in a moment."
    }

/**
 * [EvPullToRefresh], wired: pulling runs a full sync (push, then a network pull of every group the
 * person is in) through [HydrationTracker.refresh]. Every pull fetches; a pull while one is already
 * spinning is ignored. Route-level, because it reaches the sync engine; screens stay DI-free.
 */
@Composable
fun SyncRefresh(
    modifier: Modifier = Modifier,
    indicatorTop: Dp = EvTopBarHeight,
    underStatusBar: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val hydration = koinInject<HydrationTracker>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(failure) {
        if (failure != null) {
            delay(FAILURE_MS)
            failure = null
        }
    }
    EvPullToRefresh(
        refreshing = refreshing,
        onRefresh = {
            val me = auth.currentUserId.value
            if (!refreshing && me != null) {
                refreshing = true
                failure = null
                scope.launch {
                    val started = TimeSource.Monotonic.markNow()
                    val result = hydration.refresh(me.value)
                    delay(MIN_SPIN_MS - started.elapsedNow().inWholeMilliseconds)
                    refreshing = false
                    failure = refreshFailureText(result)
                }
            }
        },
        modifier = modifier,
        failure = failure,
        // Under the top bar, and under the status bar too when the screen draws beneath it.
        indicatorTop = indicatorTop + if (underStatusBar) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 0.dp,
        content = content,
    )
}
