package app.splitevenly.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** The least height of an `EvTopBar`: where a refresh spinner starts so it never covers the title. */
val EvTopBarHeight: Dp = 56.dp

/**
 * Pull down to fetch the latest from the server. Wraps a screen whose content scrolls (a `LazyColumn`
 * or a `verticalScroll`): the pull only starts once that scroll is at its top, so a screen whose empty
 * state does not scroll cannot be pulled, and must be made to scroll.
 *
 * The spinner drops in from [indicatorTop]: the screen's top bar, plus the status bar when the screen
 * draws under it. A failed refresh is never silent: [failure] shows as a toast under
 * the spinner until the caller clears it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList") // Compose's own shape: state, callback, modifier, two styling slots, content.
@Composable
fun EvPullToRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    failure: String? = null,
    indicatorTop: Dp = EvTopBarHeight,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = EvenlyTheme.colors
    val state = rememberPullToRefreshState()
    val top = indicatorTop
    // The last message stays put while the toast fades out, instead of blanking mid-fade.
    var shown by remember { mutableStateOf("") }
    if (failure != null) shown = failure
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = modifier,
        state = state,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = state,
                isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = top),
                containerColor = c.surface,
                color = c.blueText,
            )
        },
    ) {
        content()
        AnimatedVisibility(
            visible = failure != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = top + 8.dp, start = 16.dp, end = 16.dp),
        ) {
            EvToast(shown, leadingIcon = EvIcons.WifiOff)
        }
    }
}
