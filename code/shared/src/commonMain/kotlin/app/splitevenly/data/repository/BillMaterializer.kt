package app.splitevenly.data.repository

import app.splitevenly.core.id.UserId
import app.splitevenly.data.db.dao.BillParticipantDao
import app.splitevenly.data.db.dao.ExpenseDao
import app.splitevenly.data.db.dao.ExpenseItemDao
import app.splitevenly.data.db.dao.ItemClaimDao
import app.splitevenly.data.db.dao.ItemShareDao
import app.splitevenly.data.db.dao.ShareDao
import app.splitevenly.data.db.entity.ExpenseEntity
import app.splitevenly.data.db.entity.ItemShareEntity
import app.splitevenly.data.db.entity.ShareEntity
import app.splitevenly.domain.expense.BillExtras
import app.splitevenly.domain.expense.BillExtrasInput
import app.splitevenly.domain.expense.BillItem
import app.splitevenly.domain.expense.IndividualClaim
import app.splitevenly.domain.expense.SPLIT_MODE_ITEMIZED
import app.splitevenly.domain.expense.SharedMember
import app.splitevenly.domain.expense.SharedPortion
import app.splitevenly.domain.expense.TipSplitMode
import app.splitevenly.domain.expense.splitBill

/** Derive amounts locally. A server share can supply the identity of a moved guest share,
 * but never its amount, which can be stale or missing on older servers. */
class BillMaterializer(
    private val expenseDao: ExpenseDao,
    private val expenseItemDao: ExpenseItemDao,
    private val itemClaimDao: ItemClaimDao,
    private val itemShareDao: ItemShareDao,
    private val shareDao: ShareDao,
    private val participantDao: BillParticipantDao,
) {

    /**
     * Re-derive one bill's shares from its current items + claims + extras and write them with
     * deterministic ids. A participant who drops out of every claim is tombstoned; an unchanged share is
     * left untouched (so re-running on every pull doesn't churn `updated_at`/`row_version`). Never touches
     * the expense row, so a claim change doesn't mark the expense dirty (claims sync on their own).
     */
    suspend fun materialize(expense: ExpenseEntity, now: Long, remote: List<ShareEntity> = emptyList()) {
        val items = expenseItemDao.getByExpense(expense.id)
        val claims = itemClaimDao.getByExpense(expense.id)
        val sharedRows = itemShareDao.getByExpense(expense.id)
        val split = splitBill(
            items.map { BillItem(it.id, it.lineTotalSubunits, it.quantity) },
            claims.map { IndividualClaim(it.itemId, UserId(it.userId), it.quantity) },
            sharedRows.toLegacyMembers(),
            expense.toExtras().toEngine(),
            sharedPortions = sharedRows.toEnginePortions(),
            participants = participantDao.getByExpense(expense.id).map { UserId(it.userId) },
        )
        val existing = shareDao.includingRemoved(expense.id)
        val owed = split.owedByUser.toMutableMap()
        // A paid share with no current claim must still supply its allocation identity to the extra-money ledger.
        for (user in (existing + remote).map { it.userId }.distinct()) {
            if (UserId(user) !in owed && shareDao.paidIdentities(expense.id, user, remote.firstOrNull { it.userId == user }?.id).isNotEmpty()) {
                owed[UserId(user)] = 0L
            }
        }
        val preferred = remote.filter { it.deletedAt == null }.associate { it.userId to it.id }
        val keep = mutableSetOf<String>()
        val shares = owed.mapNotNull { (user, amount) ->
            val active = existing.firstOrNull { it.userId == user.value && it.deletedAt == null }
            val hint = preferred[user.value]
            val paid = shareDao.paidIdentities(expense.id, user.value, hint).singleOrNull()
            val id = paid ?: active?.id ?: hint ?: existing.firstOrNull { it.userId == user.value }?.id
                ?: "${expense.id}__${user.value}"
            keep += id
            val current = existing.firstOrNull { it.id == id }
            when {
                current == null -> ShareEntity(
                    id = id,
                    expenseId = expense.id,
                    userId = user.value,
                    shareOwedSubunits = amount,
                    createdAt = now,
                    updatedAt = now,
                )
                current.shareOwedSubunits != amount || current.deletedAt != null || current.userId != user.value ->
                    current.copy(userId = user.value, shareOwedSubunits = amount, deletedAt = null,
                        updatedAt = now, rowVersion = current.rowVersion + 1)
                else -> null
            }
        }
        val removed = existing.filter { it.deletedAt == null && it.id !in keep }.map { it.id }
        if (removed.isNotEmpty()) shareDao.softDeleteByIds(removed, now)
        if (shares.isNotEmpty()) shareDao.upsertAll(shares)
    }

    /**
     * Re-derive every itemized bill's shares across the given groups — the pull-side convergence so a
     * fresh device / non-writing participant materializes correct shares from the synced claims (P0 #3).
     */
    suspend fun rematerializeGroups(groupIds: List<String>, now: Long, remote: List<ShareEntity> = emptyList()) {
        val byExpense = remote.groupBy { it.expenseId }
        for (gid in groupIds) {
            for (e in expenseDao.getActiveByGroup(gid)) {
                if (e.splitMode == SPLIT_MODE_ITEMIZED) materialize(e, now, byExpense[e.id].orEmpty())
            }
        }
    }
}

// Shared mapping helpers (internal so BillRepositoryImpl reuses the same logic instead of duplicating it).
internal fun ExpenseEntity.toExtras() = BillExtrasInput(
    taxSubunits = taxSubunits,
    gratuitySubunits = gratuitySubunits,
    tipSubunits = tipSubunits,
    tipSplitMode = TipSplitMode.entries.firstOrNull { it.name == tipSplitMode } ?: TipSplitMode.EVEN,
    discountSubunits = discountSubunits,
    otherChargesSubunits = otherChargesSubunits,
)

internal fun BillExtrasInput.toEngine() = BillExtras(
    taxSubunits = taxSubunits,
    gratuitySubunits = gratuitySubunits,
    tipSubunits = tipSubunits,
    tipSplitMode = tipSplitMode,
    discountSubunits = discountSubunits,
    otherChargesSubunits = otherChargesSubunits,
)

// A line's sharing splits two ways: legacy rows (no portion) feed the old single all-leftover set;
// portioned rows group by portion_id into explicit slices (quantity is denormalised → take the first row's).
internal fun List<ItemShareEntity>.toLegacyMembers() =
    filter { it.portionId == null }.map { SharedMember(it.itemId, UserId(it.userId)) }

internal fun List<ItemShareEntity>.toEnginePortions(): List<SharedPortion> =
    filter { it.portionId != null }
        .groupBy { it.itemId to it.portionId!! }
        .map { (key, rows) -> SharedPortion(key.first, key.second, rows.first().quantity, rows.map { UserId(it.userId) }) }
