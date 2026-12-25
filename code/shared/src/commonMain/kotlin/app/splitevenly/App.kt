package app.splitevenly

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.auth.ThemeMode
import app.splitevenly.domain.repository.ProfileRepository
import app.splitevenly.platform.AppForeground
import app.splitevenly.platform.SecureStorage
import app.splitevenly.platform.debugLaunchLogin
import app.splitevenly.platform.imageCacheDir
import app.splitevenly.ui.navigation.CombineToastHost
import app.splitevenly.ui.navigation.EvenlyNavHost
import app.splitevenly.ui.navigation.Route
import app.splitevenly.ui.navigation.WELCOME_CAROUSEL_ENABLED
import app.splitevenly.ui.navigation.WELCOME_SEEN_KEY
import app.splitevenly.ui.screen.SplashScreen
import app.splitevenly.ui.theme.DARK_MODE_ENABLED
import app.splitevenly.ui.theme.EvenlyTheme
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import org.koin.compose.koinInject

@Composable
@Preview
fun App() {
    // Coil's singleton loader needs the Ktor network fetcher registered explicitly on Kotlin/Native
    // (no ServiceLoader on iOS), so receipt URLs (F5) render the same on Android and iOS. A bounded
    // memory + disk cache means a receipt downloads once and re-renders from disk thereafter (no repeat
    // network) — the efficiency backbone of the in-app receipt viewer.
    setSingletonImageLoaderFactory { context ->
        ImageLoader
            .Builder(context)
            .components { add(KtorNetworkFetcherFactory()) }
            .memoryCache {
                MemoryCache.Builder().maxSizePercent(context, 0.25).build()
            }.diskCache {
                DiskCache
                    .Builder()
                    .directory(imageCacheDir(context))
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }.crossfade(true)
            .build()
    }
    // Tell the sync driver whether we're on screen. Backgrounding drops the Realtime socket and stops
    // the sync loops (after a short grace); returning restarts them with a catch-up sync. STARTED is
    // the right threshold: a system alert or the app switcher leaves us STARTED, so those don't churn
    // the socket, while an actually-backgrounded app falls below it on both platforms.
    val appForeground = koinInject<AppForeground>()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, appForeground) {
        lifecycle.currentStateFlow.collect { appForeground.set(it.isAtLeast(Lifecycle.State.STARTED)) }
    }
    // Appearance follows the signed-in user's saved preference (Profile → Appearance); System honours the OS.
    val profile by koinInject<ProfileRepository>().observeProfile().collectAsStateWithLifecycle(null)
    val darkTheme =
        DARK_MODE_ENABLED &&
            when (profile?.themeMode ?: ThemeMode.System) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
    // A session restored from the last launch opens on Home; otherwise on sign-in, or on the intro
    // carousel for a first launch when WELCOME_CAROUSEL_ENABLED is on. Resolved before the
    // NavHost composes, since startDestination is locked in on first composition. null means "still
    // resolving" and the brand splash holds, so a signed-in user never sees sign-in flash before Home.
    val storage = koinInject<SecureStorage>()
    val auth = koinInject<AuthSession>()
    val startDestination by produceState<Route?>(initialValue = null) {
        value =
            when {
                auth.awaitRestoredSession() != null -> {
                    Route.Home
                }

                else -> {
                    signInFromLaunchArgs(auth, storage) ?: when {
                        !WELCOME_CAROUSEL_ENABLED || storage.contains(WELCOME_SEEN_KEY) -> Route.SignIn
                        else -> Route.Welcome
                    }
                }
            }
    }
    var splashDone by remember { mutableStateOf(false) }
    EvenlyTheme(darkTheme = darkTheme) {
        // The brand splash continues the plain blue the OS launch screen painted and draws the
        // feather in. The start destination composes underneath as soon as it resolves; the splash
        // stays on top until its draw finishes, then fades off it.
        Box(Modifier.fillMaxSize()) {
            startDestination?.let {
                EvenlyNavHost(startDestination = it)
                CombineToastHost(Modifier.align(Alignment.BottomCenter))
            }
            AnimatedVisibility(
                visible = !splashDone,
                enter = EnterTransition.None,
                exit = fadeOut(tween(SPLASH_FADE_MS)),
            ) {
                SplashScreen(ready = startDestination != null, onFinished = { splashDone = true })
            }
        }
    }
}

/** How long the splash takes to fade off the start screen once its feather has drawn. */
private const val SPLASH_FADE_MS = 250

/**
 * Debug-only: signs in with the credentials passed at launch (see [debugLaunchLogin]) and returns where to
 * start, or null to fall through to the normal sign-in path. A restored session always wins, so the
 * arguments only matter on a signed-out launch.
 */
private suspend fun signInFromLaunchArgs(
    auth: AuthSession,
    storage: SecureStorage,
): Route? {
    val login = debugLaunchLogin() ?: return null
    if (auth.signInWithPassword(login.email, login.password) !is AppResult.Ok) return null
    storage.putString(WELCOME_SEEN_KEY, "1")
    return if (auth.hasOnboardedProfile()) Route.Home else Route.Onboarding
}
