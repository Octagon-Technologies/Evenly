package app.splitevenly.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.projection.MemberWithUserRow
import kotlinx.coroutines.flow.Flow

/** DAO for `members` (02 §3.5). */
@Dao
interface MemberDao {
    @Upsert
    suspend fun upsert(member: MemberEntity)

    @Upsert
    suspend fun upsertAll(members: List<MemberEntity>)

    @Query("SELECT * FROM members WHERE group_id = :groupId AND user_id = :userId")
    suspend fun getMember(
        groupId: String,
        userId: String,
    ): MemberEntity?

    /** A join from another device may already have established the canonical membership id. */
    @Query("UPDATE members SET id = :id WHERE group_id = :groupId AND user_id = :userId AND id <> :id")
    suspend fun adoptServerId(groupId: String, userId: String, id: String)

    /** Every local row — the push side of sync. */
    @Query("SELECT * FROM members")
    suspend fun allForSync(): List<MemberEntity>

    @Query("SELECT COUNT(*) FROM members WHERE group_id = :groupId AND status = 'ACTIVE'")
    suspend fun countActiveMembers(groupId: String): Int

    /**
     * Active members oldest-join first — feeds the admin-transfer rule (03 §7.5: admin passes to
     * the longest-tenured active member).
     */
    @Query(
        """
        SELECT * FROM members
        WHERE group_id = :groupId AND status = 'ACTIVE'
        ORDER BY joined_at ASC, id ASC
        """,
    )
    suspend fun activeMembersByTenure(groupId: String): List<MemberEntity>

    /**
     * Active roster joined to each member's user for display (oldest-join first). LEFT JOIN so a
     * member whose `users` row has not synced yet still appears (null display name) — out-of-order
     * sync is expected (02 §7).
     */
    @Query(
        """
        SELECT m.user_id, u.display_name, COALESCE(u.is_placeholder, 0) AS is_placeholder,
               m.is_admin, m.joined_at, m.joined_by_link_at,
               u.venmo_handle, u.cashapp_handle, u.paypal_handle, u.zelle_handle,
               u.preferred_payment_app, u.created_by
        FROM members m
        LEFT JOIN users u ON u.id = m.user_id
        WHERE m.group_id = :groupId AND m.status = 'ACTIVE'
        ORDER BY m.joined_at ASC, m.id ASC
        """,
    )
    fun observeActiveMembersWithUser(groupId: String): Flow<List<MemberWithUserRow>>

    /** Resolve old identities for edits without making departed members available on new expenses. */
    @Query(
        """SELECT m.user_id AS userId, u.display_name AS name FROM members m
           JOIN users u ON u.id = m.user_id WHERE m.group_id = :groupId AND m.status = 'LEFT'""",
    )
    fun observeFormerNames(groupId: String): Flow<List<FormerMemberName>>

    /** Archive/unarchive a member's view of a group (04 §2.3 `set_archive`). */
    @Query(
        "UPDATE members SET archived_at = :archivedAt, updated_at = :ts, row_version = row_version + 1 WHERE group_id = :groupId AND user_id = :userId",
    )
    suspend fun setArchived(
        groupId: String,
        userId: String,
        archivedAt: Long?,
        ts: Long,
    )

    /** Soft-remove a member by user (admin removes someone, or a placeholder is merged on reconcile). */
    @Query(
        "UPDATE members SET status = 'LEFT', left_at = :ts, is_admin = 0, updated_at = :ts, row_version = row_version + 1 WHERE group_id = :groupId AND user_id = :userId",
    )
    suspend fun markLeftByUser(
        groupId: String,
        userId: String,
        ts: Long,
    )

    // Retiring a claimed placeholder membership lives in [PlaceholderMergeDao.markClaimed]: the stamp has
    // to land in the same transaction as the money it retires, and a copy here would be a way to stamp it
    // without moving the history.
}

data class FormerMemberName(val userId: String, val name: String)
