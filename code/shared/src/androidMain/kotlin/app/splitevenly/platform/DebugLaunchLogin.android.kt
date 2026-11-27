package app.splitevenly.platform

import android.content.Intent

/** Holds the `debugEmail`/`debugPassword` extras of the launching intent; MainActivity feeds it. */
object DebugLaunchArgs {
    @Volatile
    internal var login: DebugLaunchLogin? = null

    fun offer(intent: Intent?) {
        val email = intent?.getStringExtra("debugEmail")?.takeIf { it.isNotBlank() } ?: return
        val password = intent.getStringExtra("debugPassword") ?: return
        login = DebugLaunchLogin(email, password)
    }
}

internal actual fun readDebugLaunchLogin(): DebugLaunchLogin? = DebugLaunchArgs.login
