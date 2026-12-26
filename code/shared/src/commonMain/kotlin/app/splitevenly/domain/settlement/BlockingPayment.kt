package app.splitevenly.domain.settlement

import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId

/**
 * A payment that has to go before a bill's payer or currency can change: it was made to the old payer, in the
 * old currency. A netted payment is one of these, carrying the cash that moved.
 */
data class BlockingPayment(
    val ids: Set<SettlementId>,
    val from: UserId,
    val to: UserId,
    val amountSubunits: Long,
    val currency: String,
    val settledAt: Long,
    val paymentApp: String?,
    /** Other bills this payment also covered. They become unpaid again with it. */
    val alsoFor: List<String>,
)
