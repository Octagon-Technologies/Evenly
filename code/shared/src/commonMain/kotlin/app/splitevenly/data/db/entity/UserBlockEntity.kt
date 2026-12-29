package app.splitevenly.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Local mirror of `user_blocks`: someone this account blocked (docs/features/report-and-block.md).
 * Owner-scoped like [PersonLinkEntity], so only the owner's own rows ever exist on a device, which is why
 * the queries that hide names read the table without an owner filter.
 */
@Entity(tableName = "user_blocks")
@Serializable
data class UserBlockEntity(
    /** Always [idFor]: the server refuses any other id, so two devices blocking one person share a row. */
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "owner_user_id")
    val ownerUserId: String,
    @ColumnInfo(name = "blocked_user_id")
    val blockedUserId: String,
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
        fun idFor(
            owner: String,
            blocked: String,
        ) = "${owner}__$blocked"
    }
}
