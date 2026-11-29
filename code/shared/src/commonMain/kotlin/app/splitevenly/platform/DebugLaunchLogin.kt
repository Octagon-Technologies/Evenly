package app.splitevenly.platform

/** Test-account credentials handed to a debug build at launch, so a simulator or emulator run starts signed in. */
data class DebugLaunchLogin(
    val email: String,
    val password: String,
)

/**
 * The launch-argument login, or null when none was passed or this is a release build.
 *
 * Agents verifying on a fresh simulator otherwise sign in by tapping through Welcome and the password field
 * from screenshots, which is slow and breaks when the keyboard shifts the layout. iOS reads
 * `-debugEmail`/`-debugPassword` launch arguments (NSUserDefaults argument domain); Android reads the
 * `debugEmail`/`debugPassword` intent extras. The release check lives here, not in the actuals, so neither
 * platform can forget it.
 */
fun debugLaunchLogin(): DebugLaunchLogin? = if (isDebugBuild()) readDebugLaunchLogin() else null

internal expect fun readDebugLaunchLogin(): DebugLaunchLogin?
