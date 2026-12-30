package app.splitevenly.ui.navigation

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.domain.expense.Expense
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalCoroutinesApi::class)
class QuickSplitDoorTest {
    private val offline = AppResult.Err(AppError.Network(AppError.Network.Kind.Offline))

    private fun bill() =
        Expense(
            id = ExpenseId("bill"), groupId = GroupId("split"), title = "Dinner", amountSubunits = 1_000, currency = "USD",
            expenseDate = "2026-12-28", payerUserId = UserId("me"), splitMode = "EVEN", status = "ACTIVE", notes = null,
            createdBy = UserId("me"), createdAt = 1, rowVersion = 1,
        )

    private suspend fun HydrationTracker.open(
        own: Boolean,
        justCreated: Boolean = false,
        findBill: suspend () -> Expense? = { null },
    ) = resolveQuickSplit("split", "me", justCreated, this, isOwnDraft = { own }, findBill = findBill)

    @Test
    fun myUnfinishedSplitReopensTheEditorAfterItSynced() =
        runTest {
            var syncs = 0
            val hydration = HydrationTracker()
            hydration.attachSyncer { syncs++; AppResult.Ok(Unit) }
            hydration.pullFinished("me", AppResult.Ok(Unit))
            assertEquals(QuickSplitDoor.ResumeEditor, hydration.open(own = true))
            assertEquals(0, syncs)
        }

    @Test
    fun myUnfinishedSplitReopensTheEditorOffline() =
        runTest {
            val hydration = HydrationTracker()
            hydration.pullFinished("me", offline)
            assertEquals(QuickSplitDoor.ResumeEditor, hydration.open(own = true))
        }

    @Test
    fun aFirstDownloadThatNeverLandsDoesNotTrapMyUnfinishedSplit() =
        runTest {
            assertEquals(QuickSplitDoor.ResumeEditor, HydrationTracker().open(own = true))
        }

    @Test
    fun aBillSavedOnMyOtherPhoneWinsOverABlankEditor() =
        runTest {
            val hydration = HydrationTracker()
            hydration.pullStarted("me")
            var landed: Expense? = null
            val door = async { hydration.open(own = true) { landed } }
            runCurrent()
            assertFalse(door.isCompleted)
            landed = bill()
            hydration.pullFinished("me", AppResult.Ok(Unit))
            assertEquals(QuickSplitDoor.Bill(bill()), door.await())
        }

    @Test
    fun aFriendsSplitDownloadsItsBillOrSaysItHasNot() =
        runTest {
            var landed: Expense? = null
            val hydration = HydrationTracker()
            hydration.pullFinished("me", AppResult.Ok(Unit))
            hydration.attachSyncer { offline }
            assertEquals(QuickSplitDoor.NotDownloaded, hydration.open(own = false) { landed })
            hydration.attachSyncer { landed = bill(); AppResult.Ok(Unit) }
            assertEquals(QuickSplitDoor.Bill(bill()), hydration.open(own = false) { landed })
        }

    @Test
    fun aSplitStillBeingJoinedOrJustSavedNeverOpensABlankEditor() =
        runTest {
            val hydration = HydrationTracker()
            hydration.pullFinished("me", AppResult.Ok(Unit))
            assertEquals(QuickSplitDoor.NotDownloaded, hydration.open(own = true, justCreated = true))
            hydration.markGroupPending("split")
            assertEquals(QuickSplitDoor.NotDownloaded, hydration.open(own = true))
        }
}
