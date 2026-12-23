package app.splitevenly.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.entity.ItemClaimEntity
import app.splitevenly.data.db.entity.ItemShareEntity
import app.splitevenly.domain.expense.BillClaimView
import app.splitevenly.domain.expense.BillShareView
import app.splitevenly.domain.expense.ServingSnapshot
import app.splitevenly.domain.expense.servingSnapshot
import kotlinx.coroutines.flow.Flow

/**
 * DAO for `item_shares` — the auto-union shared-membership set of a "Split the bill" line. Additive:
 * adding a member upserts a row; leaving soft-deletes it (Rule 1). The active rows per item are the set.
 */
@Dao
interface ItemShareDao {
    @Upsert
    suspend fun upsert(share: ItemShareEntity)

    @Upsert
    suspend fun upsertAll(shares: List<ItemShareEntity>)

    /** All **active** share memberships on a bill (excludes tombstones) — input to the share derivation. */
    @Query("SELECT * FROM item_shares WHERE expense_id = :expenseId AND deleted_at IS NULL")
    suspend fun getByExpense(expenseId: String): List<ItemShareEntity>

    /** Reactive active memberships for the live claim screen. */
    @Query("SELECT * FROM item_shares WHERE expense_id = :expenseId AND deleted_at IS NULL")
    fun observeByExpense(expenseId: String): Flow<List<ItemShareEntity>>

    /** ALL of this user's active portion memberships on one item. A list, never `LIMIT 1`: the
     *  uniqueness key is `(item_id, user_id, portion_id)`, so one person can hold several portions of
     *  the same line at once (per-serving assignment) and a single-row read would pick arbitrarily. */
    @Query("SELECT * FROM item_shares WHERE item_id = :itemId AND user_id = :userId AND deleted_at IS NULL")
    suspend fun getActiveShares(
        itemId: String,
        userId: String,
    ): List<ItemShareEntity>

    /** All active memberships across a group's bills — input to the group-wide unresolved-bills computation. */
    @Query("SELECT * FROM item_shares WHERE group_id = :groupId AND deleted_at IS NULL")
    fun observeByGroup(groupId: String): Flow<List<ItemShareEntity>>

    /** Every local row incl. tombstones — the push side of sync. */
    @Query("SELECT * FROM item_shares")
    suspend fun allForSync(): List<ItemShareEntity>

    /** Soft-delete memberships (Rule 1): leave a share, or tombstone the shares of a removed item. */
    @Query("UPDATE item_shares SET deleted_at = :ts, updated_at = :ts, row_version = row_version + 1 WHERE id IN (:ids)")
    suspend fun softDeleteByIds(
        ids: List<String>,
        ts: Long,
    )

    /** Tombstone every active membership on an item — used when the item is removed from the bill. */
    @Query(
        "UPDATE item_shares SET deleted_at = :ts, updated_at = :ts, row_version = row_version + 1 WHERE item_id IN (:itemIds) AND deleted_at IS NULL",
    )
    suspend fun softDeleteByItems(
        itemIds: List<String>,
        ts: Long,
    )

    /** Tombstone these users' active portion memberships on one bill — taking someone off the bill.
     *  A slice they were sharing survives with its remaining members; a slice they alone held frees its
     *  units back to UNCLAIMED. */
    @Query(
        "UPDATE item_shares SET deleted_at = :ts, updated_at = :ts, row_version = row_version + 1 " +
            "WHERE expense_id = :expenseId AND user_id IN (:userIds) AND deleted_at IS NULL",
    )
    suspend fun softDeleteByExpenseAndUsers(
        expenseId: String,
        userIds: List<String>,
        ts: Long,
    )

    /** Zero every active CLAIM on an item — the claims half of the atomic servings rebuild (#15). */
    @Query(
        "UPDATE item_claims SET deleted_at = :now, updated_at = :now, row_version = row_version + 1 WHERE item_id = :itemId AND deleted_at IS NULL",
    )
    suspend fun clearClaimsForItem(
        itemId: String,
        now: Long,
    )

    @Query("SELECT quantity FROM expense_items WHERE id = :itemId AND deleted_at IS NULL")
    suspend fun servingQuantity(itemId: String): Int?

    @Query("SELECT * FROM item_claims WHERE item_id = :itemId AND deleted_at IS NULL")
    suspend fun servingClaims(itemId: String): List<ItemClaimEntity>

    @Query("SELECT * FROM item_shares WHERE item_id = :itemId")
    suspend fun allServings(itemId: String): List<ItemShareEntity>

    /**
     * Atomically re-slice an item into servings (#15): zero its claims, tombstone its existing portions,
     * and write [newPortions] — all in ONE transaction. The "Who had what?" per-serving assignment used to
     * do this as a sequence of separate repo calls in a navigation-scoped coroutine, so navigating away
     * mid-flight could cancel AFTER the teardown but BEFORE the rebuild, wiping the item's whole assignment
     * (and other devices could pull that transient empty state). Doing it in one Room transaction makes it
     * all-or-nothing across a cancel or process death. Claims live on ItemClaimDao, but the transaction
     * must span both tables, so the single claim-clearing query lives here. The caller re-derives shares
     * afterwards — they're a self-healing materialization, not part of this atomic unit.
     */
    @Transaction
    suspend fun setServings(
        itemId: String,
        newPortions: List<ItemShareEntity>,
        now: Long,
        expected: ServingSnapshot? = null,
    ): Boolean {
        val quantity = servingQuantity(itemId) ?: return false
        val claims = servingClaims(itemId)
        val prior = allServings(itemId)
        val active = prior.filter { it.deletedAt == null }
        val current = currentServings(itemId, quantity, claims, active)
        // A caller without a snapshot must never rebuild an over-assigned line from a truncated list.
        if (expected == null && current.slots.size > quantity) return false
        if (expected != null && expected != current) return false
        clearClaimsForItem(itemId, now)
        softDeleteByItems(listOf(itemId), now)
        if (newPortions.isNotEmpty()) {
            upsertAll(newPortions.map { row ->
                val existing = prior.firstOrNull { it.id == row.id }
                    ?: prior.firstOrNull { it.userId == row.userId && it.portionId == row.portionId }
                if (existing == null) row else row.copy(
                    id = existing.id,
                    createdAt = existing.createdAt,
                    rowVersion = existing.rowVersion + 2,
                )
            })
        }
        return true
    }
}

internal fun matchesServings(
    expected: ServingSnapshot,
    quantity: Int?,
    claims: List<ItemClaimEntity>,
    shares: List<ItemShareEntity>,
): Boolean {
    if (quantity != expected.quantity) return false
    return expected == currentServings(expected.itemId, quantity, claims, shares)
}

private fun currentServings(
    itemId: String,
    quantity: Int,
    claims: List<ItemClaimEntity>,
    shares: List<ItemShareEntity>,
) = servingSnapshot(
    itemId, quantity,
    claims.map { BillClaimView(it.id, it.itemId, UserId(it.userId), it.quantity) },
    shares.map { BillShareView(it.id, it.itemId, UserId(it.userId), UserId(it.addedBy), it.portionId, it.quantity) },
)
