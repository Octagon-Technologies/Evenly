package app.splitevenly.data.remote.supabase

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.repository.GroupRepositoryImpl
import app.splitevenly.data.repository.clockAt
import app.splitevenly.domain.group.NewGroup
import app.splitevenly.ui.navigation.GroupCreation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.entity.rowFingerprint
import app.splitevenly.data.db.inMemoryTestDatabase
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GroupPreviewTest {
    private fun group(id: String) = GroupEntity(
        id = id, name = "Dinner", inviteToken = "token-$id", createdBy = "host",
        createdAt = 1, updatedAt = 1, kind = GroupEntity.KIND_QUICK,
    )

    @Test
    fun aPreviewIsCleanAndCannotOverwriteOrAcknowledgeSomeoneElsesLocalEdits() = runTest {
        val db = inMemoryTestDatabase()
        try {
            val preview = group("preview")
            val guest = UserEntity(id = "u", displayName = "Alex", isPlaceholder = true, createdAt = 1, updatedAt = 1)
            val member = MemberEntity(id = "m", groupId = preview.id, userId = guest.id, joinedAt = 1, createdAt = 1, updatedAt = 1)
            db.cachePreview(preview, listOf(guest), listOf(member))
            db.groupDao().upsert(group("new"))
            val changed = preview.copy(name = "Edited locally", updatedAt = 4)
            db.groupDao().upsert(changed)
            db.cachePreview(preview)
            assertEquals(changed, db.groupDao().getById("preview"))
            val states = db.rowSyncStateDao()
            assertEquals(rowFingerprint(preview), states.forTable("groups").single().syncedHash)
            assertEquals(rowFingerprint(guest), states.forTable("users").single().syncedHash)
            assertEquals(rowFingerprint(member), states.forTable("members").single().syncedHash)
            assertTrue(states.forTable("groups").none { it.rowId == "new" })
        } finally {
            db.close()
        }
    }

    @Test
    fun anEmptyQuickSplitDownloadIsNotADraftForTheGuest() = runTest {
        val db = inMemoryTestDatabase()
        try {
            val bill = group("one")
            db.groupDao().upsert(bill)
            assertFalse(db.groupDao().isOwnQuickDraft(bill.id, "guest"))
            assertTrue(db.groupDao().isOwnQuickDraft(bill.id, "host"))
            db.cachePreview(bill)
            assertFalse(db.groupDao().isOwnQuickDraft(bill.id, "guest"))
            // Uploading the hidden group does not finish the bill: the host can still resume it.
            assertTrue(db.groupDao().isOwnQuickDraft(bill.id, "host"))
        } finally {
            db.close()
        }
    }

    @Test
    fun aSplitWhoseBillMovedIntoAGroupOrWasDeletedIsNotUnfinished() = runTest {
        val db = inMemoryTestDatabase()
        try {
            db.groupDao().upsert(group("moved").copy(mergedIntoGroupId = "trip"))
            db.groupDao().upsert(group("deleted").copy(deletedAt = 2))
            assertFalse(db.groupDao().isOwnQuickDraft("moved", "host"))
            assertFalse(db.groupDao().isOwnQuickDraft("deleted", "host"))
        } finally {
            db.close()
        }
    }

    @Test
    fun doubleTapWhileWaitingForRoomCreatesOneGroupAndOneNavigation() = runTest {
        val db = inMemoryTestDatabase()
        try {
            val repo = GroupRepositoryImpl(
                db.groupDao(), db.memberDao(), db.userDao(), db.expenseDao(), db.placeholderMergeDao(),
                db.placeholderClaimAnswerDao(), clockAt("2026-12-13"),
            )
            val creation = GroupCreation()
            val opened = mutableListOf<String>()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            suspend fun tap() {
                val result = creation.submit {
                    started.complete(Unit)
                    release.await()
                    repo.createGroup(NewGroup(name = "Dinner", baseCurrency = "USD", creatorUserId = UserId("host")))
                }
                if (result is AppResult.Ok) opened += result.value.id.value
            }
            assertTrue(creation.submit { error("disk temporarily unavailable") } is AppResult.Err)
            val first = launch { tap() }
            started.await()
            val second = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { tap() }
            release.complete(Unit)
            first.join()
            second.join()
            tap()
            val id = db.groupDao().allForSync().single().id
            assertEquals(listOf(id), opened)
            assertEquals(id, db.memberDao().allForSync().single { it.isAdmin }.groupId)
        } finally {
            db.close()
        }
    }
}
