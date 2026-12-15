package app.splitevenly.domain.settlement

import kotlin.math.abs

/**
 * One payment as the two people made it: a single settlement, or every row of a netted one
 * ([SettlementRecord.linkId]). [rows] all have [viewer] on one side and share a currency.
 */
class RecordedPayment(
    val rows: List<SettlementRecord>,
    private val viewer: String,
) {
    private val byViewer = rows.filter { it.fromUserId.value == viewer }.sumOf { it.paymentAmountSubunits }
    private val toViewer = rows.filter { it.fromUserId.value != viewer }.sumOf { it.paymentAmountSubunits }

    val viewerPaid: Boolean = byViewer > toViewer || (byViewer == toViewer && rows.first().fromUserId.value == viewer)

    /** What actually changed hands. */
    val cashSubunits: Long = abs(byViewer - toViewer)

    /** What the two sides cancelled against each other before any cash. */
    val cancelledSubunits: Long = minOf(byViewer, toViewer)

    /** The row that stands for the whole payment: the largest one the cash went through. */
    val primary: SettlementRecord =
        rows.filter { (it.fromUserId.value == viewer) == viewerPaid }.maxBy { it.paymentAmountSubunits }

    val settledAt: Long = rows.maxOf { it.settledAt }

    /** What [groupId]s inside [inScope] saw of this payment; null when it never touched them. */
    fun within(inScope: (groupId: String) -> Boolean): ScopedPayment? {
        val (here, elsewhere) = rows.partition { inScope(it.groupId.value) }
        if (here.isEmpty()) return null
        if (elsewhere.isEmpty()) return ScopedPayment(cashSubunits, viewerPaid, cancelledSubunits)
        val net = here.signedSum()
        val others = elsewhere.groupBy { it.groupId.value }.mapValues { (_, l) -> l.signedSum() }
        val cancelling = others.filterValues { it < 0L }.keys
        return when {
            // This group's side was cancelled against the others, so none of the cash is its own.
            net <= 0L -> ScopedPayment(-net, viewerPaid, -net, others.filterValues { it > 0L }.keys, allCancelled = true)

            // The only group the cash went to, so the whole of it belongs here.
            others.values.none { it > 0L } -> ScopedPayment(cashSubunits, viewerPaid, net - cashSubunits, cancelling)

            // The cash was spread over several groups. Which of them cancelled how much was never recorded.
            else -> ScopedPayment(net, viewerPaid, null, cancelling)
        }
    }

    private fun List<SettlementRecord>.signedSum(): Long =
        sumOf { if ((it.fromUserId.value == viewer) == viewerPaid) it.paymentAmountSubunits else -it.paymentAmountSubunits }
}

/**
 * A payment as one filter shows it. [cancelledSubunits] went against [cancelledWith] (group ids; empty when
 * the cancelling happened inside the filter), and is null when only the groups are known, not the split.
 */
data class ScopedPayment(
    val amountSubunits: Long,
    val viewerPaid: Boolean,
    val cancelledSubunits: Long?,
    val cancelledWith: Set<String> = emptySet(),
    /** No cash in this filter: [amountSubunits] is what cancelled out. */
    val allCancelled: Boolean = false,
)

/** [records] that involve [viewer], with the rows of each netted payment folded into one, newest first. */
fun recordedPayments(
    records: List<SettlementRecord>,
    viewer: String,
): List<RecordedPayment> =
    records
        .filter { isPaymentParty(it.fromUserId.value, it.toUserId.value, viewer) }
        .groupBy { it.linkId ?: it.id.value }
        .values
        .map { RecordedPayment(it, viewer) }
        .sortedByDescending { it.settledAt }
