package app.splitevenly.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import app.splitevenly.data.db.projection.BillPersonRow
import app.splitevenly.data.db.projection.ClaimedPlaceholderRow
import app.splitevenly.data.db.projection.LastPaymentRow
import app.splitevenly.data.db.projection.PeopleLineRow
import app.splitevenly.data.db.projection.PeoplePaymentRow
import app.splitevenly.data.db.projection.PeopleRosterRow
import kotlinx.coroutines.flow.Flow

/**
 * Read-only queries behind the People tab: every group the viewer is still in, at once. Kept apart from
 * the per-group DAOs so the cross-group shape (and its "viewer is ACTIVE here" join) lives in one place.
 */
@Dao
interface PeopleDao {
    /**
     * Outstanding lines involving [me] in either direction, across every live group [me] is ACTIVE in.
     * Both directions are needed because a group's balance with someone nets inside that group, and the
     * People tab shows the same number the group does. Paid-back lines are included (remaining 0 or below)
     * so someone who has paid it all shows under "Paid up", with the expenses that were paid.
     */
    @Query(
        """
        SELECT * FROM (
            SELECT e.group_id AS group_id, $SHOWN_GROUP_NAME AS group_name, g.emoji AS group_emoji, g.kind AS group_kind,
                   s.id AS share_id, e.id AS expense_id, $SHOWN_BILL_TITLE AS title, e.expense_date AS expense_date,
                   e.currency AS currency, s.user_id AS debtor_user_id, e.payer_user_id AS creditor_user_id,
                   s.share_owed_subunits - COALESCE((
                       SELECT SUM(sa.applied_amount_subunits) FROM settlement_allocations sa
                       INNER JOIN settlements st ON st.id = sa.settlement_id
                       WHERE sa.share_id = s.id AND st.deleted_at IS NULL), 0) AS remaining_subunits,
                   s.share_owed_subunits AS owed_subunits
            FROM shares s
            INNER JOIN expenses e ON e.id = s.expense_id
            INNER JOIN groups g ON g.id = e.group_id
            INNER JOIN members me ON me.group_id = e.group_id AND me.user_id = :me AND me.status = 'ACTIVE'
            WHERE g.deleted_at IS NULL AND g.merged_into_group_id IS NULL AND g.split_back_at IS NULL AND e.deleted_at IS NULL AND s.deleted_at IS NULL
              AND e.payer_user_id IS NOT NULL AND s.user_id <> e.payer_user_id
              AND (e.payer_user_id = :me OR s.user_id = :me)
        )
        ORDER BY expense_date ASC, expense_id ASC
        """,
    )
    fun observeLines(me: String): Flow<List<PeopleLineRow>>

    /** Who is in each of [me]'s live groups, for names and the "one person can't be in a group twice" rule. */
    @Query(
        """
        SELECT m.group_id AS group_id, $SHOWN_GROUP_NAME AS group_name, g.emoji AS group_emoji, g.kind AS group_kind, g.base_currency AS group_currency, m.user_id AS user_id,
               u.display_name AS display_name, COALESCE(u.is_placeholder, 0) AS is_placeholder
        FROM members m
        INNER JOIN groups g ON g.id = m.group_id
        INNER JOIN members me ON me.group_id = m.group_id AND me.user_id = :me AND me.status = 'ACTIVE'
        LEFT JOIN users u ON u.id = m.user_id
        WHERE g.deleted_at IS NULL AND g.merged_into_group_id IS NULL AND g.split_back_at IS NULL AND m.status = 'ACTIVE'
        """,
    )
    fun observeRoster(me: String): Flow<List<PeopleRosterRow>>

    /**
     * Typed-in names in [me]'s live groups that someone has claimed. The viewer's name links still point at
     * the placeholder id after a claim, so People maps each one to its claimer before grouping.
     */
    @Query(
        """
        SELECT DISTINCT m.user_id AS placeholder_id, m.placeholder_claimed_by AS claimed_by
        FROM members m
        INNER JOIN groups g ON g.id = m.group_id
        INNER JOIN members me ON me.group_id = m.group_id AND me.user_id = :me AND me.status = 'ACTIVE'
        WHERE g.deleted_at IS NULL AND g.merged_into_group_id IS NULL AND g.split_back_at IS NULL
          AND m.placeholder_claimed_by IS NOT NULL
        """,
    )
    fun observeClaimedPlaceholders(me: String): Flow<List<ClaimedPlaceholderRow>>

    /** Every live payment [me] made or received, for when each person last paid up and how much. */
    @Query(
        """
        SELECT st.group_id AS group_id, st.from_user_id AS from_user_id, st.to_user_id AS to_user_id,
               st.payment_currency AS currency, st.payment_amount_subunits AS amount_subunits, st.settled_at AS settled_at,
               st.link_id AS link_id, st.extra_subunits AS extra_subunits,
               $SHOWN_GROUP_NAME AS group_name, g.emoji AS group_emoji, g.kind AS group_kind
        FROM settlements st
        INNER JOIN groups g ON g.id = st.group_id
        INNER JOIN members me ON me.group_id = st.group_id AND me.user_id = :me AND me.status = 'ACTIVE'
        WHERE st.deleted_at IS NULL AND (st.from_user_id = :me OR st.to_user_id = :me)
          AND g.deleted_at IS NULL AND g.merged_into_group_id IS NULL AND g.split_back_at IS NULL
        """,
    )
    fun observePayments(me: String): Flow<List<PeoplePaymentRow>>

    /** The newest live payment [me] made or received in each of [me]'s groups: how long a settled group stays in the filter. */
    @Query(
        """
        SELECT st.group_id AS group_id, MAX(st.settled_at) AS last_at
        FROM settlements st
        INNER JOIN members me ON me.group_id = st.group_id AND me.user_id = :me AND me.status = 'ACTIVE'
        WHERE st.deleted_at IS NULL AND (st.from_user_id = :me OR st.to_user_id = :me)
        GROUP BY st.group_id
        """,
    )
    fun observeLastPayments(me: String): Flow<List<LastPaymentRow>>

    /** Everyone on each live bill in [me]'s live groups, one row per person per bill. */
    @Query(
        """
        SELECT e.group_id AS group_id, $SHOWN_GROUP_NAME AS group_name, g.emoji AS group_emoji,
               e.id AS expense_id, $SHOWN_BILL_TITLE AS title, e.expense_date AS expense_date,
               e.created_at AS expense_created_at, s.user_id AS user_id, u.display_name AS display_name,
               COALESCE(u.is_placeholder, 0) AS is_placeholder, COALESCE(u.created_at, 0) AS user_created_at,
               g.kind AS group_kind, e.amount_subunits AS amount_subunits, e.currency AS currency
        FROM shares s
        INNER JOIN expenses e ON e.id = s.expense_id
        INNER JOIN groups g ON g.id = e.group_id
        INNER JOIN members me ON me.group_id = e.group_id AND me.user_id = :me AND me.status = 'ACTIVE'
        LEFT JOIN users u ON u.id = s.user_id
        WHERE g.deleted_at IS NULL AND g.merged_into_group_id IS NULL AND g.split_back_at IS NULL AND e.deleted_at IS NULL AND s.deleted_at IS NULL
        """,
    )
    fun observeBillPeople(me: String): Flow<List<BillPersonRow>>
}
