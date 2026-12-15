package app.splitevenly.domain.balance

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.UserId

/**
 * Extra money [debtorUserId] gave [creditorUserId] that no bill has used yet (`docs/features/overpayments.md`).
 * It is already in their balance; this is what the Balances tab says about where it came from.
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
    /** Bills whose share went down after it was paid. */
    val loweredBills: List<LoweredBill> = emptyList(),
)

data class LoweredBill(
    val expenseId: ExpenseId,
    val title: String,
    /** The share as it is now, which is [extraSubunits] less than was paid on it. */
    val owedSubunits: Long,
    val extraSubunits: Long,
)
