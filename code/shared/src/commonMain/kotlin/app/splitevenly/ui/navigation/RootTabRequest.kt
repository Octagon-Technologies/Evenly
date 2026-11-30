package app.splitevenly.ui.navigation

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Asks the root shell to switch tabs from a screen pushed over it, such as a group's "See all groups"
 * (`docs/features/unified-balances-and-cross-group-claims.md`, D3). The shell's tab is state inside the Home
 * destination, not a route, so a pushed screen cannot set it directly; it posts here and pops back to Home.
 */
internal object RootTabRequest {
    val pending = MutableStateFlow<RootTab?>(null)
}
