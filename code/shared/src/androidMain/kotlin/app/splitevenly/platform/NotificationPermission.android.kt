package app.splitevenly.platform

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Android [NotificationPermission]. `POST_NOTIFICATIONS` is a runtime grant only on 13+ (TIRAMISU);
 * below that Android still exposes an app-wide delivery switch, but there is no runtime prompt.
 *
 * The launcher is registered dynamically against the foreground activity and unregistered on result —
 * the same one-shot pattern as [FilePicker], which is what lets a plain (non-Activity) caller like the
 * onboarding route drive the prompt.
 */
actual class NotificationPermission(
    private val activityProvider: () -> ComponentActivity?,
) {
    actual suspend fun status(): NotificationPermissionStatus {
        val activity = activityProvider() ?: return NotificationPermissionStatus.NotDetermined
        val enabled = activity.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        if (enabled) return NotificationPermissionStatus.Granted
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(activity) ||
            activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ||
            preferences(activity).getBoolean(ASKED, false)
        ) {
            return NotificationPermissionStatus.Denied
        }
        return NotificationPermissionStatus.NotDetermined
    }

    actual suspend fun request(): Boolean {
        val activity = activityProvider() ?: return false
        when (status()) {
            NotificationPermissionStatus.Granted, NotificationPermissionStatus.NotApplicable -> return true
            NotificationPermissionStatus.Denied -> return false
            NotificationPermissionStatus.NotDetermined -> Unit
        }
        return suspendCancellableCoroutine { cont ->
            val key = "evenly_notif_permission_${counter.incrementAndGet()}"
            var launcher: ActivityResultLauncher<String>? = null
            launcher =
                activity.activityResultRegistry.register(
                    key,
                    ActivityResultContracts.RequestPermission(),
                ) { isGranted ->
                    preferences(activity).edit().putBoolean(ASKED, true).apply()
                    launcher?.unregister()
                    cont.resume(isGranted)
                }
            cont.invokeOnCancellation { launcher.unregister() }
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun preferences(activity: ComponentActivity) =
        activity.getSharedPreferences("evenly_notification_permission", Context.MODE_PRIVATE)

    private fun granted(activity: ComponentActivity): Boolean =
        activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val ASKED = "asked"
        val counter = AtomicInteger(0)
    }
}
