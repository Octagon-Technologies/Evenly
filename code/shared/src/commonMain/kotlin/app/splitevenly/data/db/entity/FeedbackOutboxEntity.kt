package app.splitevenly.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * **Device-local outbox** for feedback tickets, mirroring [ReceiptUploadEntity]: deliberately absent
 * from `SyncEngine.SYNCED_TABLES` and *not* `@Serializable`. One row per ticket whose POST has not yet
 * been accepted by the `feedback` edge function.
 *
 * **Why a table and not a direct POST.** Someone reporting a bill that went wrong is, very often,
 * standing in the restaurant where it went wrong, on a network that barely works. ADMIN_FEEDBACK_SPEC.md
 * §4.4 asks for submission to be offline-tolerant by name. A row here survives process death and reboot;
 * a coroutine holding the text does not.
 *
 * The owner only selects which session may send a row. The server still derives the author from
 * that session's token. Null marks an upgraded draft with no provable owner. Never send it.
 *
 * On success the row is deleted. The table therefore only ever holds work that is pending or failing.
 */
@Entity(tableName = "feedback_outbox")
data class FeedbackOutboxEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "type")
    val type: String,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "message")
    val message: String,
    /** Captured at enqueue, not at send: the point is the version the bug was seen on. */
    @ColumnInfo(name = "app_version")
    val appVersion: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    /** Bounded by `FeedbackOutbox.MAX_ATTEMPTS` so a permanently failing row cannot retry forever. */
    @ColumnInfo(name = "attempts")
    val attempts: Int = 0,
    @ColumnInfo(name = "owner_user_id")
    val ownerUserId: String? = null,
    /** Set only on a content report (docs/features/report-and-block.md): what kind of thing, and which one. */
    @ColumnInfo(name = "report_kind")
    val reportKind: String? = null,
    @ColumnInfo(name = "report_subject_id")
    val reportSubjectId: String? = null,
    @ColumnInfo(name = "report_group_id")
    val reportGroupId: String? = null,
)
