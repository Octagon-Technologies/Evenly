package app.splitevenly.data.repository

import app.splitevenly.data.db.dao.PaymentRemoval
import app.splitevenly.data.db.dao.SettlementDao
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.SettlementEntity
import app.splitevenly.domain.activity.HistoryEventType
import app.splitevenly.newId

/**
 * The tag on a removal's history detail, `removed:<amount>:<from>:payer:<changed expense>:<settlement>`. Sync
 * reads it to send the removal with the edit that needs it, and to put the payment back if that edit loses,
 * which a removal somebody made on purpose must never do.
 */
private const val PAYER_CHANGE_TAG = "payer"

internal fun HistoryEventEntity.payerChangePaymentId(): String? {
    val parts = detail?.split(":", limit = 6) ?: return null
    return parts.getOrNull(5)?.takeIf { parts[0] == "removed" && parts[3] == PAYER_CHANGE_TAG }
}

/** The log keeps what was tried: nothing is erased, and it no longer claims a payment went that did not. */
internal fun HistoryEventEntity.asKeptPayment(): HistoryEventEntity =
    copy(detail = detail?.split(":")?.let { "kept:${it[1]}:${it[2]}" }, rowVersion = rowVersion + 1)

/** Every live row of the payments on [expenseId], the other rows of a netted payment included. */
internal suspend fun SettlementDao.livePaymentRows(expenseId: String): List<SettlementEntity> {
    val here = liveOnExpense(expenseId)
    val linked = here.mapNotNull { it.linkId }.distinct().flatMap { liveByLink(it) }
    return (here + linked).distinctBy { it.id }
}

/** Null when [agreed] misses a live payment on the bill: the editor was never shown it. */
internal suspend fun SettlementDao.planRemoval(
    expenseId: String,
    agreed: Set<String>,
    actorId: String?,
    now: Long,
): PaymentRemoval? {
    if (liveOnExpense(expenseId).any { it.id !in agreed }) return null
    val rows = livePaymentRows(expenseId)
    val history =
        rows.flatMap { row ->
            val shareIds = allocationsForSettlement(row.id).map { it.shareId }
            val bills = if (shareIds.isEmpty()) emptyList() else shareExpenses(shareIds).map { it.expenseId }.distinct()
            bills.map { bill ->
                HistoryEventEntity(
                    id = newId(),
                    expenseId = bill,
                    groupId = row.groupId,
                    actorUserId = actorId,
                    type = HistoryEventType.SETTLEMENT_REMOVED.name,
                    detail = "removed:${row.paymentAmountSubunits}:${row.fromUserId}:$PAYER_CHANGE_TAG:$expenseId:${row.id}",
                    createdAt = now,
                )
            }
        }
    return PaymentRemoval(rows.map { it.id }, history)
}
