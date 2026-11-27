package app.splitevenly.ui.navigation

import app.splitevenly.platform.SecureStorage

private const val SHARE_TIP_SHOWN = "share_tip_shown"
private const val SHARE_TIP_PENDING_GROUP = "share_tip_pending_group"

/**
 * Queues the share-button tip for the group just created, unless this device has shown it before.
 * Queued rather than passed as a nav arg so `Route.GroupHome` keeps one shape for every door into a group.
 */
suspend fun SecureStorage.queueShareTip(groupId: String) {
    if (!contains(SHARE_TIP_SHOWN)) putString(SHARE_TIP_PENDING_GROUP, groupId)
}

/**
 * True once, for the group the tip was queued for. Marked shown as it is taken, so leaving the screen
 * without tapping it still counts: the tip is a one-time hint, not a step.
 */
suspend fun SecureStorage.takeShareTip(groupId: String): Boolean {
    if (getString(SHARE_TIP_PENDING_GROUP) != groupId) return false
    putString(SHARE_TIP_SHOWN, "1")
    remove(SHARE_TIP_PENDING_GROUP)
    return true
}
