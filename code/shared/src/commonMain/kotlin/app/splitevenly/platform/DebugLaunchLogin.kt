package app.splitevenly.platform

/** Test-account credentials handed to a debug build at launch, so a simulator or emulator run starts signed in. */
data class DebugLaunchLogin(
    val email: String,
    val password: String,
)

/**
 * The launch-argument login, or null when none was passed or this is a release build.
 *
 * The only way into a seeded test account: the sign-in form shows a password field for the store review
 * account alone. iOS reads
 * `-debugEmail`/`-debugPassword` launch arguments (NSUserDefaults argument domain); Android reads the
 * `debugEmail`/`debugPassword` intent extras. The release check lives here, not in the actuals, so neither
 * platform can forget it.
 */
fun debugLaunchLogin(): DebugLaunchLogin? = if (isDebugBuild()) readDebugLaunchLogin() else null

internal expect fun readDebugLaunchLogin(): DebugLaunchLogin?
