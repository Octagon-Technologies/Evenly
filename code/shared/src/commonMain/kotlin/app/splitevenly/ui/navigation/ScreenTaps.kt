package app.splitevenly.ui.navigation

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavOptionsBuilder

/**
 * Whether [screen] is still the one on top. A screen stays tappable while it fades out, so a quick second
 * tap reaches it after it has been left. Unguarded, that second Back also closed Home, which left a blank
 * window until the app was killed, and a second tap on a row opened the same screen twice.
 *
 * Asks "is it on top", not "is it RESUMED": a new screen is only resumed once its fade ends, so that check
 * would swallow a real tap made in the first moments.
 */
internal fun NavHostController.isOn(screen: NavBackStackEntry): Boolean = currentBackStackEntry?.id == screen.id

/** Leaves [screen], if it is still on top and has something underneath. */
internal fun NavHostController.goBack(screen: NavBackStackEntry) {
    if (isOn(screen) && previousBackStackEntry != null) popBackStack()
}

/** Opens [route] from [screen], if it is still on top. */
internal fun NavHostController.open(
    screen: NavBackStackEntry,
    route: Route,
    options: NavOptionsBuilder.() -> Unit = {},
) {
    if (isOn(screen)) navigate(route, options)
}
