package app.splitevenly.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Local mirror of `group_suggestion_dismissals`: "Not now" or "Don't suggest" on the Home make-a-group
 * card, for one set of people ([peopleKey]). Owner-scoped like [PersonLinkEntity] and synced so the
 * choice follows the account to a reinstall or a second phone. [seenExpenseIds] is comma-joined.
 */
@Entity(
    tableName = "group_suggestion_dismissals",
    indices = [Index(value = ["owner_user_id", "people_key"], unique = true)],
)
@Serializable
data class GroupSuggestionDismissalEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "owner_user_id")
    val ownerUserId: String,
    @ColumnInfo(name = "people_key")
    val peopleKey: String,
    @ColumnInfo(name = "kind")
    val kind: String = KIND_NOT_NOW,
    @ColumnInfo(name = "seen_expense_ids")
    val seenExpenseIds: String = "",
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long = 1,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long? = null,
) {
    companion object {
        const val KIND_NOT_NOW = "NOT_NOW"
        const val KIND_NEVER = "NEVER"
    }
}
