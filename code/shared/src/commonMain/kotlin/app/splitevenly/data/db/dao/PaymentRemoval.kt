package app.splitevenly.data.db.dao

import app.splitevenly.data.db.entity.HistoryEventEntity

/** The payments a payer or currency change takes with it, written in the same transaction as the change. */
data class PaymentRemoval(
    val ids: List<String>,
    val history: List<HistoryEventEntity>,
)
