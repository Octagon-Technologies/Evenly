package app.splitevenly.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import platform.UIKit.UIApplication
import platform.UIKit.UIStatusBarStyleDefault
import platform.UIKit.UIStatusBarStyleLightContent
import platform.UIKit.setStatusBarStyle

@Composable
actual fun SystemBarsAppearance(darkTheme: Boolean) {
    // No-op: on iOS the status-bar background blends via StatusBarScrim, and status-bar text contrast
    // is managed by the system. Driving it per-theme needs UIViewController-level config in the host,
    // which isn't worth the complexity for the contrast win.
}

/**
 * Works through the application because SwiftUI hosts the Compose controller and never asks it for a
 * status-bar style. Needs `UIViewControllerBasedStatusBarAppearance` = false in the host's Info.plist.
 */
@Composable
actual fun StatusBarIcons(light: Boolean) {
    DisposableEffect(light) {
        val app = UIApplication.sharedApplication
        app.setStatusBarStyle(if (light) UIStatusBarStyleLightContent else UIStatusBarStyleDefault, animated = true)
        onDispose { app.setStatusBarStyle(UIStatusBarStyleDefault, animated = true) }
    }
}
