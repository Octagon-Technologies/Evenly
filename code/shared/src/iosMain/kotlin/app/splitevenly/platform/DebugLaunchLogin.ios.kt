package app.splitevenly.platform

import platform.Foundation.NSUserDefaults

// `-debugEmail x` on the launch command line lands in the volatile argument domain, so nothing persists
// between launches.
internal actual fun readDebugLaunchLogin(): DebugLaunchLogin? {
    val defaults = NSUserDefaults.standardUserDefaults
    val email = defaults.stringForKey("debugEmail")?.takeIf { it.isNotBlank() } ?: return null
    val password = defaults.stringForKey("debugPassword") ?: return null
    return DebugLaunchLogin(email, password)
}
