package app.splitevenly.domain.settlement

import app.splitevenly.domain.fx.convertSubunits
import kotlin.math.ceil
import kotlin.math.roundToLong

/** A share a payment can pay down, with the rate from its currency into the payment's; null when they match. */
data class ConvertibleShare(
    val shareId: String,
    val currency: String,
    val remainingSubunits: Long,
    val rate: Double? = null,
) {
    val remainingInPayment: Long get() = rate?.let { convertSubunits(remainingSubunits, it) } ?: remainingSubunits
}

/** What one share takes: [appliedSubunits] in the share's own currency, [inPaymentSubunits] in the payment's. */
data class ConvertedAllocation(
    val shareId: String,
    val appliedSubunits: Long,
    val inPaymentSubunits: Long,
    val rate: Double?,
)

/**
 * Pays [paymentSubunits] (in the payment's currency) down [shares] in the order given, oldest first.
 *
 * A share the payment clears takes its whole remaining in its own currency, so it reads as paid off exactly, and a
 * converted share within [conversionSlack] of clearing clears. Only a share the cash runs out on is converted back
 * from the payment's currency. Cash left after every share clears stays unallocated: within the slack, the caller
 * records it as rounding.
 */
fun allocateConverted(
    paymentSubunits: Long,
    shares: List<ConvertibleShare>,
): List<ConvertedAllocation> {
    var left = paymentSubunits
    val out = mutableListOf<ConvertedAllocation>()
    for (share in shares) {
        if (left <= 0L) break
        if (share.remainingSubunits <= 0L) continue
        val room = share.remainingInPayment
        if (room <= 0L) continue
        // Within the rounding slack of clearing it, it clears: what Settle asks for splits each converted side as
        // one figure, which can sit a subunit or two from these shares converted one at a time.
        val slack = share.rate?.let { conversionSlack(listOf(it)) } ?: 0L
        if (left >= room - slack) {
            val take = minOf(left, room)
            out += ConvertedAllocation(share.shareId, share.remainingSubunits, take, share.rate)
            left -= take
        } else {
            val applied =
                share.rate?.let { (left / it).roundToLong().coerceIn(0L, share.remainingSubunits) } ?: left
            if (applied > 0L) out += ConvertedAllocation(share.shareId, applied, left, share.rate)
            left = 0L
        }
    }
    return out
}

/**
 * How far the converted allocations may sum from the payment: up to half a share-currency subunit's worth of the
 * payment currency, plus one, for each converted allocation. `save_payment` and `check_mobile_allocation` allow the
 * same slack, so the two sides must change together.
 */
fun conversionSlack(rates: List<Double>): Long = rates.sumOf { ceil(it / 2.0).toLong() + 1L }
