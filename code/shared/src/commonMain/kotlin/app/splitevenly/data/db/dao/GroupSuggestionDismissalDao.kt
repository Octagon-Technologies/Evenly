package app.splitevenly.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.splitevenly.data.db.entity.GroupSuggestionDismissalEntity
import kotlinx.coroutines.flow.Flow

/** DAO for the owner's "Not now" / "Don't suggest" answers to the Home make-a-group card. */
@Dao
interface GroupSuggestionDismissalDao {
    @Upsert
    suspend fun upsertAll(rows: List<GroupSuggestionDismissalEntity>)

    @Query("UPDATE group_suggestion_dismissals SET id = :canonicalId WHERE id = :oldId")
    suspend fun adoptCanonicalId(
        oldId: String,
        canonicalId: String,
    )

    /** Every local row, tombstones included: the push side of sync. */
    @Query("SELECT * FROM group_suggestion_dismissals")
    suspend fun allForSync(): List<GroupSuggestionDismissalEntity>

    @Query("SELECT * FROM group_suggestion_dismissals WHERE owner_user_id = :ownerUserId AND deleted_at IS NULL")
    fun observeLive(ownerUserId: String): Flow<List<GroupSuggestionDismissalEntity>>

    @Query(
        "SELECT * FROM group_suggestion_dismissals WHERE owner_user_id = :ownerUserId AND people_key = :peopleKey",
    )
    suspend fun find(
        ownerUserId: String,
        peopleKey: String,
    ): GroupSuggestionDismissalEntity?
}
