package app.splitevenly.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Local mirror of `groups` (02 §3.4). `admin_user_id` is nullable — NULL means the group is
 * abandoned (zero active members, AC-INV-005). `deleted_at` drives soft delete.
 */
@Entity(
    tableName = "groups",
    indices = [Index(value = ["invite_token"], unique = true)],
)
@Serializable
data class GroupEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "emoji")
    val emoji: String = "💸",
    @ColumnInfo(name = "base_currency")
    val baseCurrency: String = "USD",
    @ColumnInfo(name = "admin_user_id")
    val adminUserId: String? = null,
    @ColumnInfo(name = "invite_token")
    val inviteToken: String,
    @ColumnInfo(name = "invite_token_rotated_at")
    val inviteTokenRotatedAt: Long? = null,
    @ColumnInfo(name = "reminder_cadence")
    val reminderCadence: String = "WEEKLY",
    @ColumnInfo(name = "last_conflict_reminder_at")
    val lastConflictReminderAt: Long? = null,
    @ColumnInfo(name = "storage_bytes_used")
    val storageBytesUsed: Long = 0,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "created_by")
    val createdBy: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long = 1,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long? = null,
    /**
     * Who deleted the group, so Recently deleted can say "Deleted by Andrew" rather than leaving four
     * other people to guess. Any ACTIVE member may delete *and* restore, so this is the only record of
     * which one it was.
     */
    @ColumnInfo(name = "deleted_by")
    val deletedBy: String? = null,
    /**
     * [KIND_GROUP] or [KIND_QUICK]. A quick split is a hidden group holding one bill
     * (docs/features/one-time-splits.md): Home lists it as a bill card and never opens a group screen for it.
     */
    @ColumnInfo(name = "kind", defaultValue = KIND_GROUP)
    val kind: String = KIND_GROUP,
    /**
     * Set on a one-time bill's hidden group once its bill has moved into a real group
     * (docs/features/make-group-from-bills.md). Retired, never deleted: hidden everywhere, and never in
     * Recently deleted.
     */
    @ColumnInfo(name = "merged_into_group_id")
    val mergedIntoGroupId: String? = null,
    /** Set on a group made from one-time bills once "Back to one-time bills" returned them. Hidden. */
    @ColumnInfo(name = "split_back_at")
    val splitBackAt: Long? = null,
) {
    companion object {
        const val KIND_GROUP = "group"
        const val KIND_QUICK = "quick"
    }
}
