package app.splitevenly.data.repository

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.asErr
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.UserBlockDao
import app.splitevenly.data.db.entity.UserBlockEntity
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.moderation.BlockedPerson
import app.splitevenly.domain.repository.BlockRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class, ExperimentalCoroutinesApi::class)
class BlockRepositoryImpl(
    private val dao: UserBlockDao,
    private val auth: AuthSession,
    private val clock: Clock = Clock.System,
) : BlockRepository {
    override fun observeBlocked(): Flow<List<BlockedPerson>> =
        auth.currentUserId.flatMapLatest { me ->
            if (me == null) {
                flowOf(emptyList())
            } else {
                dao.observeBlocked(me.value).map { rows ->
                    rows.map { BlockedPerson(UserId(it.userId), it.displayName, it.blockedAt) }
                }
            }
        }

    override suspend fun block(userId: UserId): AppResult<Unit> = write(userId, blocked = true)

    override suspend fun unblock(userId: UserId): AppResult<Unit> = write(userId, blocked = false)

    private suspend fun write(
        userId: UserId,
        blocked: Boolean,
    ): AppResult<Unit> {
        val me = auth.currentUserId.value
        if (me == null || me == userId) {
            return AppError.Validation(mapOf("user" to AppError.Validation.Reason.Required)).asErr()
        }
        val id = UserBlockEntity.idFor(me.value, userId.value)
        val existing = dao.getById(id)
        if ((existing != null && existing.deletedAt == null) == blocked) return AppResult.Ok(Unit)
        // Always past the stored stamp, or a quick Undo on a slow clock would lose the merge to the block.
        val now = maxOf(clock.nowEpochMillis(), (existing?.updatedAt ?: 0L) + 1)
        dao.upsertAll(
            listOf(
                existing?.copy(
                    updatedAt = now,
                    rowVersion = existing.rowVersion + 1,
                    deletedAt = if (blocked) null else now,
                ) ?: UserBlockEntity(id, me.value, userId.value, createdAt = now, updatedAt = now),
            ),
        )
        return AppResult.Ok(Unit)
    }
}
