package app.splitevenly.data.db.projection

import androidx.room.ColumnInfo

/**
 * One share owed by a member to the member who paid. [remainingSubunits] is owed minus applied, before extra
 * money is used on it, and negative when more was paid than is owed now: read it through
 * [app.splitevenly.data.repository.GroupLedger], never on its own.
 */
data class DebtRow(
    @ColumnInfo(name = "share_id") val shareId: String,
    @ColumnInfo(name = "group_id") val groupId: String,
    @ColumnInfo(name = "expense_id") val expenseId: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "expense_date") val expenseDate: String,
    @ColumnInfo(name = "currency") val currency: String,
    @ColumnInfo(name = "debtor_user_id") val debtorUserId: String,
    @ColumnInfo(name = "creditor_user_id") val creditorUserId: String,
    @ColumnInfo(name = "owed_subunits") val owedSubunits: Long,
    @ColumnInfo(name = "remaining_subunits") val remainingSubunits: Long,
)

/** The extra part of one live payment. */
data class ExtraRow(
    @ColumnInfo(name = "group_id") val groupId: String,
    @ColumnInfo(name = "from_user_id") val fromUserId: String,
    @ColumnInfo(name = "to_user_id") val toUserId: String,
    @ColumnInfo(name = "currency") val currency: String,
    @ColumnInfo(name = "extra_subunits") val extraSubunits: Long,
    @ColumnInfo(name = "settled_at") val settledAt: Long,
)
