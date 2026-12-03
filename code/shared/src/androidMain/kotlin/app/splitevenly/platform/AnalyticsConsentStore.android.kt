package app.splitevenly.platform

import android.app.Application
import android.content.Context
import android.content.SharedPreferences

actual object AnalyticsConsentStore {
    private const val PREFS_NAME = "evenly_analytics_consent"
    private const val KEY = "granted"

    // Context-free for the same reason as isDebugBuild(): setupAnalytics runs before Koin. Application.onCreate
    // has already run by then, so ActivityThread.currentApplication() is set.
    private fun prefs(): SharedPreferences? =
        runCatching {
            val app =
                Class
                    .forName("android.app.ActivityThread")
                    .getMethod("currentApplication")
                    .invoke(null) as? Application
            app?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull()

    actual fun read(): Boolean? {
        val p = prefs() ?: return null
        return if (p.contains(KEY)) p.getBoolean(KEY, false) else null
    }

    actual fun write(granted: Boolean) {
        prefs()?.edit()?.putBoolean(KEY, granted)?.apply()
    }
}
