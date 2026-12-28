package app.splitevenly.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.splitevenly.data.db.entity.ShareEntity
import app.splitevenly.data.db.projection.DebtRow
import app.splitevenly.data.db.projection.ExtraRow
import app.splitevenly.data.db.projection.ReconcileExpenseRow
import app.splitevenly.data.db.projection.ShareRow
import kotlinx.coroutines.flow.Flow

/**
 * DAO for `shares` (02 §3.8).
 *
 * `remaining` is **never stored** — every read derives it as
 * `owed − Σ(applied allocations of non-voided settlements)`, and the payer's own share is always 0
 * (a person can't owe themselves). Deriving it on read means a split edit can never wipe recorded
 * payments and "settled" always reflects ground truth (the owed split + the settlement allocations).
 */
@Dao
interface ShareDao {
    @Upsert
    suspend fun upsert(share: ShareEntity)

    @Upsert
    suspend fun upsertAll(shares: List<ShareEntity>)

    /** The expense's **active** shares (excludes tombstones) — the input to an edit/reconcile merge. */
    @Query("SELECT * FROM shares WHERE expense_id = :expenseId AND deleted_at IS NULL")
    suspend fun getByExpense(expenseId: String): List<ShareEntity>

    /** Reuse a moved identity only with a matching live payment and a verified ownership link.
     * A fresh pull may have allocations and the placeholder link before any local derived share. */
    @Query(
        """
        SELECT DISTINCT a.share_id FROM settlement_allocations a
        JOIN settlements st ON st.id = a.settlement_id AND st.group_id = a.group_id
        JOIN expenses e ON e.id = :expenseId AND e.group_id = a.group_id
        WHERE st.deleted_at IS NULL AND st.from_user_id = :userId AND a.applied_currency = e.currency
          AND (a.share_id = :remoteId OR a.share_id = :expenseId || '__' || :userId
            OR EXISTS (SELECT 1 FROM shares s WHERE s.id = a.share_id AND s.expense_id = :expenseId AND s.user_id = :userId)
            OR EXISTS (SELECT 1 FROM members m WHERE m.group_id = e.group_id AND m.placeholder_claimed_by = :userId
              AND a.share_id = :expenseId || '__' || m.user_id))
        """,
    )
    suspend fun paidIdentities(expenseId: String, userId: String, remoteId: String?): List<String>

    @Query("SELECT * FROM shares WHERE expense_id = :expenseId")
    suspend fun includingRemoved(expenseId: String): List<ShareEntity>

    /** Every local row (incl. tombstones) — the push side of sync. */
    @Query("SELECT * FROM shares")
    suspend fun allForSync(): List<ShareEntity>

    /** Soft-delete shares removed by an edit (Rule 1): tombstone so the removal syncs, never hard-delete. */
    @Query("UPDATE shares SET deleted_at = :ts, updated_at = :ts, row_version = row_version + 1 WHERE id IN (:ids)")
    suspend fun softDeleteByIds(
        ids: List<String>,
        ts: Long,
    )

    /** Active shares of an expense with their **derived** remaining — the detail view. */
    @Query(
        """
        SELECT s.id AS id, s.expense_id AS expense_id, s.user_id AS user_id,
               s.share_owed_subunits AS share_owed_subunits,
               CASE WHEN e.payer_user_id IS NOT NULL AND s.user_id = e.payer_user_id THEN 0
                    ELSE s.share_owed_subunits - COALESCE((
                        SELECT SUM(sa.applied_amount_subunits) FROM settlement_allocations sa
                        INNER JOIN settlements st ON st.id = sa.settlement_id
                        WHERE sa.share_id = s.id AND st.deleted_at IS NULL), 0)
               END AS remaining_subunits,
               s.share_units AS share_units, s.share_percentage AS share_percentage,
               s.share_exact_subunits AS share_exact_subunits
        FROM shares s INNER JOIN expenses e ON e.id = s.expense_id
        WHERE s.expense_id = :expenseId AND s.deleted_at IS NULL
        """,
    )
    fun observeByExpense(expenseId: String): Flow<List<ShareRow>>

    /**
     * Every active share of a non-deleted expense in a group, with **derived** remaining — the input
     * to the spending tracker (grouped back to expenses by the repository to form [ExpenseWithShares]).
     */
    @Query(
        """
        SELECT s.id AS id, s.expense_id AS expense_id, s.user_id AS user_id,
               s.share_owed_subunits AS share_owed_subunits,
               CASE WHEN e.payer_user_id IS NOT NULL AND s.user_id = e.payer_user_id THEN 0
                    ELSE s.share_owed_subunits - COALESCE((
                        SELECT SUM(sa.applied_amount_subunits) FROM settlement_allocations sa
                        INNER JOIN settlements st ON st.id = sa.settlement_id
                        WHERE sa.share_id = s.id AND st.deleted_at IS NULL), 0)
               END AS remaining_subunits,
               s.share_units AS share_units, s.share_percentage AS share_percentage,
               s.share_exact_subunits AS share_exact_subunits
        FROM shares s INNER JOIN expenses e ON e.id = s.expense_id
        WHERE e.group_id = :groupId AND e.deleted_at IS NULL AND s.deleted_at IS NULL
        """,
    )
    fun observeByGroup(groupId: String): Flow<List<ShareRow>>

    /** AC-INV-001: must equal `expenses.amount_subunits`. `COALESCE` so no-rows returns 0, not null. */
    @Query("SELECT COALESCE(SUM(share_owed_subunits), 0) FROM shares WHERE expense_id = :expenseId AND deleted_at IS NULL")
    suspend fun sumOwed(expenseId: String): Long

    /**
     * How many non-voided settlement allocations point at this expense's shares — "has anybody actually
     * paid against this?", asked of the ground truth rather than of a stored flag.
     *
     * The caller is `ExpenseRepositoryImpl.editExpense`, which uses it to refuse a **currency** change
     * (R1). Tombstoned shares count deliberately: their allocations are still live history that a
     * re-denomination would silently re-interpret. A voided settlement does not, because its allocations
     * have already stopped offsetting anything (every derived-remaining query filters the same way).
     */
    @Query(
        """
        SELECT COUNT(*) FROM settlement_allocations sa
        INNER JOIN settlements st ON st.id = sa.settlement_id
        INNER JOIN shares s ON s.id = sa.share_id
        WHERE s.expense_id = :expenseId AND st.deleted_at IS NULL
        """,
    )
    suspend fun appliedAllocationCount(expenseId: String): Int

    /**
     * Every share in a group that one member owes another, paid or not, with **derived** remaining (owed minus
     * applied). Every balance, settle list and payment allocation starts here and goes through
     * `GroupLedger`, so they all see the same extra money. Leaves out the payer's own share, outside-payer
     * expenses (no member to owe), and deleted shares and expenses. Oldest first.
     */
    @Query(DEBTS)
    fun observeDebts(groupId: String): Flow<List<DebtRow>>

    @Query(DEBTS)
    suspend fun debts(groupId: String): List<DebtRow>

    /** What live payments in a group gave beyond what was owed. */
    @Query(EXTRAS)
    fun observeExtras(groupId: String): Flow<List<ExtraRow>>

    @Query(EXTRAS)
    suspend fun extras(groupId: String): List<ExtraRow>

    /** Distinct parent expenses of the given shares. */
    @Query("SELECT DISTINCT expense_id FROM shares WHERE id IN (:shareIds)")
    suspend fun expenseIdsForShares(shareIds: List<String>): List<String>

    // NOTE: there is deliberately no blind `UPDATE shares SET user_id = …` reassignment here. It produced
    // two active rows with the same (expense_id, user_id) whenever the claimer was already in the expense
    // — silent locally, rejected by the server's partial unique index, taking the expense's sync with it.
    // The placeholder merge folds collisions instead; see [PlaceholderMergeDao].

    /** The expenses a (placeholder) user is booked into — the claim cards on the Reconcile screen. */
    @Query(
        """
        SELECT $SHOWN_BILL_TITLE AS title, e.amount_subunits AS amount_subunits
        FROM shares s INNER JOIN expenses e ON e.id = s.expense_id
        WHERE s.user_id = :userId AND e.group_id = :groupId AND e.deleted_at IS NULL AND s.deleted_at IS NULL
        ORDER BY e.expense_date ASC
        """,
    )
    suspend fun expensesForUser(
        groupId: String,
        userId: String,
    ): List<ReconcileExpenseRow>
}

private const val DEBTS =
    """
    SELECT s.id AS share_id, e.group_id AS group_id, s.expense_id AS expense_id, $SHOWN_BILL_TITLE AS title,
           e.expense_date AS expense_date, e.currency AS currency, s.user_id AS debtor_user_id,
           e.payer_user_id AS creditor_user_id, s.share_owed_subunits AS owed_subunits,
           s.share_owed_subunits - COALESCE((
               SELECT SUM(sa.applied_amount_subunits) FROM settlement_allocations sa
               INNER JOIN settlements st ON st.id = sa.settlement_id
               WHERE sa.share_id = s.id AND st.deleted_at IS NULL), 0) AS remaining_subunits
    FROM shares s INNER JOIN expenses e ON e.id = s.expense_id
    WHERE e.group_id = :groupId AND e.deleted_at IS NULL AND s.deleted_at IS NULL
      AND e.payer_user_id IS NOT NULL AND s.user_id <> e.payer_user_id
    ORDER BY e.expense_date ASC, s.expense_id ASC, s.id ASC
    """

private const val EXTRAS =
    """
    SELECT group_id, from_user_id, to_user_id, payment_currency AS currency, extra_subunits, settled_at
    FROM settlements
    WHERE group_id = :groupId AND deleted_at IS NULL AND extra_subunits > 0
    """
