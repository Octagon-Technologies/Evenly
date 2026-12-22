package app.splitevenly.data.db.projection

import androidx.room.ColumnInfo

/**
 * One outstanding share line in a group the viewer is an ACTIVE member of, where the viewer is either
 * the debtor or the creditor. Remaining is derived (owed minus applied, voided payments excluded).
 */
data class PeopleLineRow(
    @ColumnInfo(name = "group_id") val groupId: String,
    @ColumnInfo(name = "group_name") val groupName: String,
    @ColumnInfo(name = "group_emoji") val groupEmoji: String,
    @ColumnInfo(name = "group_kind") val groupKind: String,
    @ColumnInfo(name = "share_id") val shareId: String,
    @ColumnInfo(name = "expense_id") val expenseId: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "expense_date") val expenseDate: String,
    @ColumnInfo(name = "currency") val currency: String,
    @ColumnInfo(name = "debtor_user_id") val debtorUserId: String,
    @ColumnInfo(name = "creditor_user_id") val creditorUserId: String,
    @ColumnInfo(name = "remaining_subunits") val remainingSubunits: Long,
    @ColumnInfo(name = "owed_subunits") val owedSubunits: Long,
)

/** An ACTIVE member of one of the viewer's live groups, joined to its user row for the name. */
data class PeopleRosterRow(
    @ColumnInfo(name = "group_id") val groupId: String,
    @ColumnInfo(name = "group_name") val groupName: String,
    @ColumnInfo(name = "group_emoji") val groupEmoji: String,
    @ColumnInfo(name = "group_kind") val groupKind: String,
    @ColumnInfo(name = "group_currency") val groupCurrency: String,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "display_name") val displayName: String?,
    @ColumnInfo(name = "is_placeholder") val isPlaceholder: Boolean,
)

/** One live payment the viewer made or received, in any live group they are ACTIVE in. */
data class PeoplePaymentRow(
    @ColumnInfo(name = "group_id") val groupId: String,
    @ColumnInfo(name = "from_user_id") val fromUserId: String,
    @ColumnInfo(name = "to_user_id") val toUserId: String,
    @ColumnInfo(name = "currency") val currency: String,
    @ColumnInfo(name = "amount_subunits") val amountSubunits: Long,
    @ColumnInfo(name = "settled_at") val settledAt: Long,
    @ColumnInfo(name = "link_id") val linkId: String?,
    @ColumnInfo(name = "extra_subunits") val extraSubunits: Long,
    @ColumnInfo(name = "group_name") val groupName: String,
    @ColumnInfo(name = "group_emoji") val groupEmoji: String,
    @ColumnInfo(name = "group_kind") val groupKind: String,
)

/** When the viewer last paid or was paid in one group, epoch millis. */
data class LastPaymentRow(
    @ColumnInfo(name = "group_id") val groupId: String,
    @ColumnInfo(name = "last_at") val lastAt: Long,
)

/** A typed-in name in one of the viewer's groups that a real account has since claimed. */
data class ClaimedPlaceholderRow(
    @ColumnInfo(name = "placeholder_id") val placeholderId: String,
    @ColumnInfo(name = "claimed_by") val claimedBy: String,
)

/** One person on one live bill in a group the viewer is ACTIVE in: what the name suggestions match on. */
data class BillPersonRow(
    @ColumnInfo(name = "group_id") val groupId: String,
    @ColumnInfo(name = "group_name") val groupName: String,
    @ColumnInfo(name = "group_emoji") val groupEmoji: String,
    @ColumnInfo(name = "expense_id") val expenseId: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "expense_date") val expenseDate: String,
    @ColumnInfo(name = "expense_created_at") val expenseCreatedAt: Long,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "display_name") val displayName: String?,
    @ColumnInfo(name = "is_placeholder") val isPlaceholder: Boolean,
    @ColumnInfo(name = "user_created_at") val userCreatedAt: Long,
    @ColumnInfo(name = "group_kind") val groupKind: String,
    @ColumnInfo(name = "amount_subunits") val amountSubunits: Long,
    @ColumnInfo(name = "currency") val currency: String,
)
