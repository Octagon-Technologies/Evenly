package app.splitevenly.data.db.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.splitevenly.data.db.entity.UserBlockEntity
import kotlinx.coroutines.flow.Flow

data class BlockedPersonRow(
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "display_name") val displayName: String?,
    @ColumnInfo(name = "blocked_at") val blockedAt: Long,
)

/** A bill's name for display (expenses aliased `e`). Every query that shows one uses this, never `e.title`. */
internal const val SHOWN_BILL_TITLE =
    "CASE WHEN e.created_by IN (SELECT blocked_user_id FROM user_blocks WHERE deleted_at IS NULL) " +
        "THEN 'Hidden bill' ELSE e.title END"

/** A group's name for display (groups aliased `g`): a one-time split's hidden group is named after its bill. */
internal const val SHOWN_GROUP_NAME =
    "CASE WHEN g.kind = 'quick' AND g.created_by IN (SELECT blocked_user_id FROM user_blocks WHERE deleted_at IS NULL) " +
        "THEN 'Hidden bill' ELSE g.name END"

@Dao
interface UserBlockDao {
    @Upsert
    suspend fun upsertAll(rows: List<UserBlockEntity>)

    /** Every local row, tombstones included: the push side of sync. */
    @Query("SELECT * FROM user_blocks")
    suspend fun allForSync(): List<UserBlockEntity>

    @Query("SELECT * FROM user_blocks WHERE id = :id")
    suspend fun getById(id: String): UserBlockEntity?

    @Query("SELECT blocked_user_id FROM user_blocks WHERE deleted_at IS NULL")
    fun observeBlockedIds(): Flow<List<String>>

    @Query(
        """
        SELECT b.blocked_user_id AS user_id, u.display_name AS display_name, b.updated_at AS blocked_at
        FROM user_blocks b LEFT JOIN users u ON u.id = b.blocked_user_id
        WHERE b.owner_user_id = :ownerUserId AND b.deleted_at IS NULL
        ORDER BY b.updated_at DESC, b.id ASC
        """,
    )
    fun observeBlocked(ownerUserId: String): Flow<List<BlockedPersonRow>>
}
