package app.splitevenly.platform

import io.github.samuolis.posthog.PostHog
import io.github.samuolis.posthog.PostHogConfig
import io.github.samuolis.posthog.PostHogContext
import io.github.samuolis.posthog.SessionRecordingConfig

/**
 * Common implementation — posthog-kmp's `PostHog` singleton works from any source set (Android/iOS).
 */
class PostHogAnalytics : EvAnalytics {
    // The SDK hides its ID while opted out, so an old account ID can only be dropped after opting back in.
    private var userId: String? = null

    override fun capture(
        event: String,
        properties: Map<String, Any>,
    ) {
        PostHog.capture(event, unlinkable(properties))
    }

    override fun unlinkAccount(userId: String) {
        this.userId = userId
        if (PostHog.getDistinctId().equals(userId, ignoreCase = true)) PostHog.reset()
    }

    override fun reset() {
        userId = null
        PostHog.reset()
    }

    override fun setEnabled(enabled: Boolean) {
        if (enabled) {
            PostHog.optIn()
            userId?.let(::unlinkAccount)
        } else {
            PostHog.optOut()
        }
    }
}

/**
 * Initializes the PostHog SDK. Must run before Koin starts so [PostHogAnalytics] (bound in each
 * platform's `platformModule`) can call `PostHog.*` immediately once Koin finishes.
 * Android: call with `PostHogContext(application)` from `Application.onCreate`.
 * iOS: call with the no-arg `PostHogContext()` from `MainViewController`.
 *
 * Starts opted out unless [AnalyticsConsentPolicy] says this device may send: in an opt-in region nothing,
 * session recordings included, leaves the device until the user says yes.
 */
fun setupAnalytics(
    context: PostHogContext,
    debug: Boolean,
) {
    PostHog.setup(
        config =
            PostHogConfig(
                apiKey = PostHogCredentials.API_KEY,
                host = PostHogCredentials.HOST,
                debug = debug,
                optOut = !AnalyticsConsentPolicy.isEnabled(AnalyticsConsentStore.read(), deviceRegionCode()),
                captureApplicationLifecycleEvents = true,
                captureScreenViews = true,
                autocapture = true,
                // Kept on by owner decision (Dec 2026). Wireframe mode in posthog-kmp 0.1.4 does not draw Compose
                // text or images, so recordings hold taps and timing, not names or amounts. Newer versions
                // record masked screenshots: recheck the privacy policy before upgrading. Network and log capture
                // stay off because request URLs and logs contain account and group IDs.
                sessionRecording =
                    SessionRecordingConfig(
                        enabled = true,
                        maskAllTextInputs = true,
                        maskAllImages = true,
                        captureNetworkTelemetry = false,
                        captureLogs = false,
                    ),
            ),
        context = context,
    )
}
