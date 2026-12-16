package app.splitevenly.domain.balance

import app.splitevenly.core.id.UserId

/**
 * Extra money [debtorUserId] gave [creditorUserId] that no bill has used yet (`docs/features/overpayments.md`).
 * It is already in their balance; this is what the Balances tab checks for a payment recorded twice.
 */
data class Overpayment(
    val debtorUserId: UserId,
    val creditorUserId: UserId,
    val currency: String,
    val overpaidSubunits: Long,
    /**
     * Their last two payments were for the same amount: the same payment is probably recorded twice. Two
     * different amounts are two real payments, however far past the debt they go.
     */
    val repeatedPayment: Boolean = false,
    /** The part that came from shares going down after they were paid, not from a payment. */
    val loweredSubunits: Long = 0,
)
