package app.splitevenly.domain.settlement

import app.splitevenly.domain.people.SplitTarget

/** One open expense between the viewer and a person, as ticked on Settle. All lines share one currency. */
data class NetLine(
    val groupId: String,
    val expenseId: String,
    /** ISO day. */
    val expenseDate: String,
    /** The viewer owes this one; false when the person owes the viewer. */
    val youOwe: Boolean,
    val amountSubunits: Long,
    /** Extra money waiting to be paid back, not an expense; [expenseId] is then only a key. */
    val isExtra: Boolean = false,
)

/** One settlement to write: money in one direction, in one group, confined to [expenseIds]. */
data class NetLeg(
    val groupId: String,
    /** The viewer is the one paying in this leg. */
    val viewerPays: Boolean,
    val amountSubunits: Long,
    val expenseIds: List<String>,
    /** The part of [amountSubunits] that goes to no bill: paid ahead, or paying someone's extra back. */
    val extraSubunits: Long = 0,
)

/**
 * How a typed amount is recorded on a person or group settle, where paying more than is owed is allowed.
 *
 * Up to what is ticked it pays the ticked lines. Above that it pays everything open, oldest first, and only what
 * is past all of it is paid ahead.
 */
class CashPlan(
    ticked: NetPayment,
    all: NetPayment,
    viewerPays: Boolean,
    val paidSubunits: Long,
) {
    private val everything = all.viewerPays == viewerPays && all.netSubunits > 0

    /** The payer is paying other lines than the ones they ticked, because the amount is past those. */
    val beyondTicked: Boolean = paidSubunits > ticked.netSubunits && all.lines.size > ticked.lines.size

    val net: NetPayment = if (beyondTicked && everything) all else ticked

    /** Paid ahead: more than [net] needs. */
    val extraSubunits: Long = (paidSubunits - net.netSubunits).coerceAtLeast(0L)

    /** What the other person owes the payer afterwards, when anything. */
    val owedBackSubunits: Long = (paidSubunits - if (everything || all.netSubunits == 0L) all.netSubunits else -all.netSubunits).coerceAtLeast(0L)
}

/**
 * What settling [lines] comes to (D-02): the smaller side cancels out in full, and only the difference is
 * paid in cash.
 *
 * The ledger still stores both directions, so a net payment is written as one settlement per group and
 * direction. Inside a group the two directions cancel first; what is left of the smaller side cancels against
 * other groups, oldest group first.
 */
class NetPayment(
    val lines: List<NetLine>,
) {
    val youOweSubunits: Long = lines.filter { it.youOwe }.sumOf { it.amountSubunits }
    val theyOweSubunits: Long = lines.filterNot { it.youOwe }.sumOf { it.amountSubunits }

    /** The viewer pays the difference; false when the person does, or when the two sides are even. */
    val viewerPays: Boolean = youOweSubunits > theyOweSubunits

    /** The cash that clears everything in [lines]. */
    val netSubunits: Long = if (viewerPays) youOweSubunits - theyOweSubunits else theyOweSubunits - youOweSubunits

    private class Side(
        val groupId: String,
        val lines: List<NetLine>,
    ) {
        val amount = lines.sumOf { it.amountSubunits }
        val oldestDate = lines.minOf { it.expenseDate }
        private val bills = lines.filterNot { it.isExtra }

        /** Bills first; whatever is left pays extra money back, which takes a payment with nothing under it. */
        fun leg(
            viewerPays: Boolean,
            amountSubunits: Long,
        ): NetLeg {
            val extra = (amountSubunits - bills.sumOf { it.amountSubunits }).coerceAtLeast(0L)
            return NetLeg(groupId, viewerPays, amountSubunits, if (extra == amountSubunits) emptyList() else bills.map { it.expenseId }, extra)
        }
    }

    private fun sides(youOwe: Boolean): List<Side> =
        lines
            .filter { it.youOwe == youOwe && it.amountSubunits > 0 }
            .groupBy { it.groupId }
            .map { (groupId, l) -> Side(groupId, l) }
            .sortedWith(compareBy<Side> { it.oldestDate }.thenBy { it.groupId })

    /** The side the cash pays down, oldest group first. */
    private val larger = sides(viewerPays)
    private val smaller = sides(!viewerPays)

    /** How much of each larger-side group is paid off by cancelling rather than cash. */
    private val cancelled: Map<String, Long> =
        buildMap {
            val smallerIn = smaller.associate { it.groupId to it.amount }
            larger.forEach { put(it.groupId, minOf(it.amount, smallerIn[it.groupId] ?: 0L)) }
            var left = smaller.sumOf { it.amount } - values.sum()
            for (side in larger) {
                val take = minOf(left, side.amount - getValue(side.groupId))
                put(side.groupId, getValue(side.groupId) + take)
                left -= take
            }
        }

    /** Where the cash can go: what each group still needs after cancelling. Adds up to [netSubunits]. */
    val targets: List<SplitTarget> =
        larger.mapNotNull { side ->
            val room = side.amount - cancelled.getValue(side.groupId)
            if (room > 0) SplitTarget(side.groupId, room, side.oldestDate) else null
        }

    /**
     * The settlements for paying [cash] (group id to amount, within [targets]). The smaller side is always
     * cleared in full, however small the cash is.
     *
     * Cash above [netSubunits] goes in [extraSubunits]: it is recorded as paid ahead in [extraGroupId], by the
     * viewer when [extraFromViewer], on that group's own leg when it has one.
     */
    fun legs(
        cash: Map<String, Long>,
        extraSubunits: Long = 0L,
        extraGroupId: String? = null,
        extraFromViewer: Boolean = viewerPays,
    ): List<NetLeg> {
        val legs =
            smaller.map { it.leg(!viewerPays, it.amount) } +
                larger.mapNotNull { side ->
                    val amount = cancelled.getValue(side.groupId) + (cash[side.groupId] ?: 0L).coerceAtLeast(0L)
                    if (amount > 0) side.leg(viewerPays, amount) else null
                }
        if (extraSubunits <= 0L || extraGroupId == null) return legs
        val at = legs.indexOfFirst { it.groupId == extraGroupId && it.viewerPays == extraFromViewer }
        if (at < 0) return legs + NetLeg(extraGroupId, extraFromViewer, extraSubunits, emptyList(), extraSubunits)
        return legs.mapIndexed { i, leg ->
            if (i != at) leg else leg.copy(amountSubunits = leg.amountSubunits + extraSubunits, extraSubunits = leg.extraSubunits + extraSubunits)
        }
    }
}
