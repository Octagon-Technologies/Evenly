package app.splitevenly.platform

import platform.Foundation.NSUserDefaults

actual object AnalyticsConsentStore {
    private const val KEY = "evenly_analytics_consent_granted"

    actual fun read(): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        return if (defaults.objectForKey(KEY) != null) defaults.boolForKey(KEY) else null
    }

    actual fun write(granted: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(granted, KEY)
    }
}
