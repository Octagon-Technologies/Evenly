package app.splitevenly.domain.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.moderation.BlockedPerson
import kotlinx.coroutines.flow.Flow

/** The signed-in account's private block list. A block changes what is shown, never what is owed. */
interface BlockRepository {
    /** Newest first. */
    fun observeBlocked(): Flow<List<BlockedPerson>>

    suspend fun block(userId: UserId): AppResult<Unit>

    suspend fun unblock(userId: UserId): AppResult<Unit>
}
