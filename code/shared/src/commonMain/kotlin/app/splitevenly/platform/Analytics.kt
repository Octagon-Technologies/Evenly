package app.splitevenly.platform

/**
 * Thin analytics facade over the platform SDK (PostHog, via posthog-kmp on both Android and iOS).
 * Common code calls this; the platform modules bind the concrete implementation via Koin.
 * All methods are fire-and-forget — never suspend, never throw.
 *
 * PRIVACY: never send amounts, member names, emails, group names, expense titles, or receipt contents.
 * Counts, enums and durations only. Every event name lives in [AnalyticsEvents] — no bare literals.
 *
 * Usage data is not linked to an account: events carry PostHog's random per-install ID, and [unlinkable]
 * drops any ID that also exists in our database. The privacy policy and `PrivacyInfo.xcprivacy` promise this.
 */
interface EvAnalytics {
    /** Record a user action with optional key/value properties. */
    fun capture(
        event: String,
        properties: Map<String, Any> = emptyMap(),
    )

    /**
     * Drop [userId] if this install still reports under it. Versions before Jan 2027 identified the account and
     * the SDK persists that ID, so without this an updated install would stay linked. Safe on every restore.
     */
    fun unlinkAccount(userId: String)

    /** Start a new random ID (call on sign-out / account deletion). */
    fun reset()

    /** Start or stop sending anything, session recordings included. Only [AnalyticsConsent] calls this. */
    fun setEnabled(enabled: Boolean)
}

/** Property keys whose values match a database row, which would let an event be traced back to a person. */
private val LINKING_KEYS = setOf("user_id", "group_id", "expense_id", "item_id", "scan_id")

/** [properties] without the IDs that could be looked up in our database. */
internal fun unlinkable(properties: Map<String, Any>): Map<String, Any> = properties.filterKeys { it !in LINKING_KEYS }
