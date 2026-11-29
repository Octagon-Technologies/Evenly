package app.splitevenly.data.db.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One allocation of a payment, with the bill its share belongs to. */
data class AllocationBillRow(
    @ColumnInfo(name = "settlement_id") val settlementId: String,
    @ColumnInfo(name = "expense_id") val expenseId: String,
)

/** Reads behind "Back to one-time bills" (make-group-from-bills.md §2.7). Read-only: the move is server-side. */
@Dao
interface RegroupDao {
    /** Bills the server moved into [groupId]: each has a MOVED_TO_GROUP history row there. */
    @Query("SELECT DISTINCT expense_id FROM expense_history WHERE group_id = :groupId AND type = 'MOVED_TO_GROUP'")
    fun observeMovedBillIds(groupId: String): Flow<List<String>>

    /** Every expense in [groupId], deleted ones too: adding one and deleting it still used the group. */
    @Query("SELECT id FROM expenses WHERE group_id = :groupId")
    fun observeExpenseIds(groupId: String): Flow<List<String>>

    /** Voided payments too, for the same reason. */
    @Query(
        """
        SELECT a.settlement_id AS settlement_id, s.expense_id AS expense_id
        FROM settlement_allocations a
        INNER JOIN shares s ON s.id = a.share_id
        WHERE a.group_id = :groupId
        """,
    )
    fun observeAllocationBills(groupId: String): Flow<List<AllocationBillRow>>
}
