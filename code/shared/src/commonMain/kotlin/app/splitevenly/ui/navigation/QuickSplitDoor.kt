package app.splitevenly.ui.navigation

import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.expense.Expense
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Longest an unfinished split waits on the session's first download before the editor opens anyway. */
private const val FIRST_PULL_WAIT_MS = 3_000L

/** Where opening a quick split lands. */
internal sealed interface QuickSplitDoor {
    data class Bill(
        val bill: Expense,
    ) : QuickSplitDoor

    /** The viewer named the people but never saved the bill: back to the editor. */
    data object ResumeEditor : QuickSplitDoor

    /** Someone else's split whose bill has not reached this phone. */
    data object NotDownloaded : QuickSplitDoor
}

/**
 * Decides where a quick split opens.
 *
 * A split with no bill means two different things. For its creator it is unfinished, synced or not, and
 * no download can produce a bill that was never saved. For anyone else the bill exists and is still on
 * its way. The creator's case waits briefly for the session's first pull, so a bill they saved on another
 * phone wins over a blank editor, but it never fails: offline, the editor still opens.
 */
internal suspend fun resolveQuickSplit(
    groupId: String,
    viewer: String,
    justCreated: Boolean,
    hydration: HydrationTracker,
    isOwnDraft: suspend () -> Boolean,
    findBill: suspend () -> Expense?,
): QuickSplitDoor {
    findBill()?.let { return QuickSplitDoor.Bill(it) }
    val joining = hydration.observePendingGroup(groupId).first() != null
    if (!justCreated && !joining && isOwnDraft()) {
        withTimeoutOrNull(FIRST_PULL_WAIT_MS) {
            hydration.observeUserReadiness(viewer).first { it != ListReadiness.Waiting }
        }
        return findBill()?.let { QuickSplitDoor.Bill(it) } ?: QuickSplitDoor.ResumeEditor
    }
    hydration.retry(viewer)
    return findBill()?.let { QuickSplitDoor.Bill(it) } ?: QuickSplitDoor.NotDownloaded
}
