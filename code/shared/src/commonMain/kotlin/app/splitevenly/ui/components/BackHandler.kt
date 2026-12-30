package app.splitevenly.ui.components

import androidx.compose.runtime.Composable

/**
 * Runs [onBack] for the system back gesture; the innermost enabled handler wins.
 *
 * Split per platform because Android must register the same way NavHost does. AndroidX re-registers its
 * handlers when the app returns to the foreground, so one using the newer navigation-event API directly
 * could fall behind NavHost's and let back skip an unsaved-changes prompt.
 */
@Composable
expect fun BackHandler(enabled: Boolean = true, onBack: () -> Unit)
