package app.splitevenly.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The user's analytics choice, persisted per device. `null` means they have never chosen.
 *
 * Lives in plain platform preferences, not [SecureStorage]: sign-out clears SecureStorage, and an opt-out
 * that silently reverts on the next sign-in would be a consent violation. Context-free (an `object`) so
 * [setupAnalytics] can read it before Koin starts.
 */
expect object AnalyticsConsentStore {
    fun read(): Boolean?

    fun write(granted: Boolean)
}

/**
 * Where analytics may run by default and where they need an explicit yes first.
 *
 * Opt-in regions: the EU/EEA (ePrivacy Art. 5(3) needs consent before reading or writing on the device) and
 * Canada (Quebec's Law 25 needs tracking off by default; a locale cannot tell Quebec from the rest of Canada,
 * so all of Canada is treated as opt-in). An unknown region is treated as opt-in too. Everywhere else,
 * including the US, the UK (Data (Use and Access) Act 2025 analytics exemption) and Kenya, analytics run by
 * default with the Settings toggle as the opt-out.
 */
object AnalyticsConsentPolicy {
    val OPT_IN_REGIONS: Set<String> =
        setOf(
            // EU 27
            "AT",
            "BE",
            "BG",
            "HR",
            "CY",
            "CZ",
            "DK",
            "EE",
            "FI",
            "FR",
            "DE",
            "GR",
            "HU",
            "IE",
            "IT",
            "LV",
            "LT",
            "LU",
            "MT",
            "NL",
            "PL",
            "PT",
            "RO",
            "SK",
            "SI",
            "ES",
            "SE",
            // Rest of the EEA
            "IS",
            "LI",
            "NO",
            "CA",
        )

    fun requiresOptIn(region: String?): Boolean = region == null || region.uppercase() in OPT_IN_REGIONS

    fun isEnabled(
        stored: Boolean?,
        region: String?,
    ): Boolean = stored ?: !requiresOptIn(region)

    fun needsPrompt(
        stored: Boolean?,
        region: String?,
    ): Boolean = stored == null && requiresOptIn(region)
}

/** The analytics switch the UI reads and writes: [enabled] drives the Settings toggle, [needsPrompt] the one-time ask. */
class AnalyticsConsent(
    private val analytics: EvAnalytics,
    private val store: ConsentStorage = PlatformConsentStorage,
    private val region: String? = deviceRegionCode(),
) {
    data class State(
        val enabled: Boolean,
        val needsPrompt: Boolean,
    )

    private val _state = MutableStateFlow(compute(store.read()))
    val state: StateFlow<State> = _state.asStateFlow()

    fun set(enabled: Boolean) {
        store.write(enabled)
        analytics.setEnabled(enabled)
        _state.value = compute(enabled)
    }

    private fun compute(stored: Boolean?) =
        State(
            enabled = AnalyticsConsentPolicy.isEnabled(stored, region),
            needsPrompt = AnalyticsConsentPolicy.needsPrompt(stored, region),
        )

    /** Seam over [AnalyticsConsentStore] so tests don't touch device preferences. */
    interface ConsentStorage {
        fun read(): Boolean?

        fun write(granted: Boolean)
    }

    private object PlatformConsentStorage : ConsentStorage {
        override fun read() = AnalyticsConsentStore.read()

        override fun write(granted: Boolean) = AnalyticsConsentStore.write(granted)
    }
}
