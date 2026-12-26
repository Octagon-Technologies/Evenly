package app.splitevenly.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import app.splitevenly.data.db.entity.ExpenseEntity
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.ShareEntity
import kotlinx.coroutines.flow.Flow

/** DAO for `expenses` (02 §3.7). Owns the expense+shares write transactions (02 §7.5). */
@Dao
interface ExpenseDao {
    @Upsert
    suspend fun upsert(expense: ExpenseEntity)

    @Upsert
    suspend fun upsertAll(expenses: List<ExpenseEntity>)

    @Query("SELECT * FROM expenses WHERE id = :id")
    suspend fun getById(id: String): ExpenseEntity?

    /** All non-deleted expenses in a group, one-shot. */
    @Query("SELECT * FROM expenses WHERE group_id = :groupId AND deleted_at IS NULL ORDER BY expense_date ASC, id ASC")
    suspend fun getActiveByGroup(groupId: String): List<ExpenseEntity>

    /** Every local row (incl. soft-deleted) — the push side of sync. */
    @Query("SELECT * FROM expenses")
    suspend fun allForSync(): List<ExpenseEntity>

    @Query("SELECT * FROM expenses WHERE id = :id AND deleted_at IS NULL")
    fun observeById(id: String): Flow<ExpenseEntity?>

    @Query("SELECT EXISTS(SELECT 1 FROM expenses WHERE id = :id AND deleted_at IS NOT NULL)")
    fun observeIsDeleted(id: String): Flow<Boolean>

    /**
     * Group home feed (U-3): non-deleted expenses newest-first. `id DESC` is the stable tiebreaker
     * within a day — and because IDs are UUIDv7 (time-sortable), it orders same-day rows by creation
     * time without a separate column.
     */
    @Query(
        """
        SELECT * FROM expenses
        WHERE group_id = :groupId AND deleted_at IS NULL
        ORDER BY expense_date DESC, id DESC
        """,
    )
    fun observeByGroup(groupId: String): Flow<List<ExpenseEntity>>

    // Payer reassignment and the post-merge split_version touch live in [PlaceholderMergeDao]: they are
    // steps of the placeholder merge and have to run inside its transaction, not next to it.

    // --- Shares (declared here so the expense + its shares write in one transaction) ------------

    @Upsert
    suspend fun upsertShares(shares: List<ShareEntity>)

    /** Tombstone the shares an edit removed (Rule 1): soft-delete so the removal syncs, never hard-delete. */
    @Query("UPDATE shares SET deleted_at = :ts, updated_at = :ts, row_version = row_version + 1 WHERE id IN (:ids)")
    suspend fun softDeleteSharesByIds(
        ids: List<String>,
        ts: Long,
    )

    /** Soft-delete an expense (04 §2.3 `delete_expense`); status becomes DELETED, version bumps. */
    @Query("UPDATE expenses SET deleted_at = :ts, status = 'DELETED', updated_at = :ts, row_version = row_version + 1 WHERE id = :id")
    suspend fun softDelete(
        id: String,
        ts: Long,
    )

    // --- Transactions ---------------------------------------------------------------------------

    /** Insert an expense and its shares atomically (AC-INV-001 enforced by the caller). */
    @Transaction
    suspend fun insertWithShares(
        expense: ExpenseEntity,
        shares: List<ShareEntity>,
    ) {
        upsert(expense)
        upsertShares(shares)
    }

    @Query("SELECT * FROM shares WHERE expense_id = :id AND deleted_at IS NULL")
    suspend fun activeEditShares(id: String): List<ShareEntity>

    /** Payments a payer or currency change would strand. */
    @Query(
        """SELECT DISTINCT p.id FROM settlement_allocations a
           JOIN settlements p ON p.id = a.settlement_id
           JOIN shares s ON s.id = a.share_id
           WHERE s.expense_id = :id AND p.deleted_at IS NULL""",
    )
    suspend fun livePaymentIds(id: String): List<String>

    @Query("UPDATE settlements SET deleted_at = :ts, updated_at = :ts, row_version = row_version + 1 WHERE id IN (:ids) AND deleted_at IS NULL")
    suspend fun voidPaymentsForEdit(
        ids: List<String>,
        ts: Long,
    )

    @Upsert
    suspend fun upsertEditHistory(events: List<HistoryEventEntity>)

    /**
     * Apply an expense edit atomically: update the expense, soft-delete the shares the edit removed,
     * and upsert the surviving/added shares. Removed shares are tombstoned (not hard-deleted) so the
     * removal syncs; surviving participants keep their share `id` (caller does the identity merge), so
     * settlement allocations stay linked and `remaining` re-derives instead of resetting (edit_expense).
     */
    @Transaction
    suspend fun replaceWithShares(
        expense: ExpenseEntity,
        shares: List<ShareEntity>,
        removedShareIds: List<String>,
        ts: Long,
        expected: ExpenseEntity,
        expectedShares: List<ShareEntity>,
        removal: PaymentRemoval? = null,
    ): Boolean {
        if (getById(expense.id) != expected) return false
        // A payment can land after form validation but before this writer acquired the transaction.
        if ((expected.payerUserId != expense.payerUserId || expected.currency != expense.currency) &&
            livePaymentIds(expense.id).any { it !in removal?.ids.orEmpty() }
        ) return false
        if (activeEditShares(expense.id).toSet() != expectedShares.toSet()) return false
        if (removal != null) {
            voidPaymentsForEdit(removal.ids, ts)
            upsertEditHistory(removal.history)
        }
        upsert(expense)
        if (removedShareIds.isNotEmpty()) softDeleteSharesByIds(removedShareIds, ts)
        upsertShares(shares)
        return true
    }

    /** Tombstone the local shares the server's canonical set no longer contains (adoption cleanup). */
    @Query(
        "UPDATE shares SET deleted_at = :now, updated_at = :now, row_version = row_version + 1 WHERE expense_id = :expenseId AND deleted_at IS NULL AND id NOT IN (:keepIds)",
    )
    suspend fun softDeleteLocalSharesNotIn(
        expenseId: String,
        keepIds: List<String>,
        now: Long,
    )

    /**
     * Conditional adoption (versioning #8): overwrite from the server's canonical ONLY if the local
     * expense still matches the [expectedRowVersion] we snapshotted before the merge RPC. A user edit
     * landing while the RPC was in flight bumps `row_version`, so we detect it and SKIP adoption —
     * otherwise the round-trip's canonical would silently clobber that just-made edit (which then never
     * re-dirties). Returns true iff it adopted; false leaves the local (newer) edit intact to re-push.
     */
    @Transaction
    suspend fun overwriteFromServerIfUnchanged(
        expectedRowVersion: Long,
        expense: ExpenseEntity,
        serverShares: List<ShareEntity>,
        now: Long,
    ): Boolean {
        val current = getById(expense.id)
        if (current == null || current.rowVersion != expectedRowVersion) return false
        upsert(expense)
        softDeleteLocalSharesNotIn(expense.id, serverShares.map { it.id }, now)
        upsertShares(serverShares)
        return true
    }

    /**
     * Conditional adoption of just the expense row (versioning #8), for an ITEMIZED bill whose shares are
     * a local derived materialization (adopted by re-running the materializer, not the server set). Skips
     * if a user edit bumped `row_version` during the merge round-trip. Returns true iff it adopted.
     */
    @Transaction
    suspend fun upsertFromServerIfUnchanged(
        expectedRowVersion: Long,
        expense: ExpenseEntity,
    ): Boolean {
        val current = getById(expense.id)
        if (current == null || current.rowVersion != expectedRowVersion) return false
        upsert(expense)
        return true
    }
}
