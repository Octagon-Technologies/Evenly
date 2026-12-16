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
)

/** One settlement to write: money in one direction, in one group, confined to [expenseIds]. */
data class NetLeg(
    val groupId: String,
    /** The viewer is the one paying in this leg. */
    val viewerPays: Boolean,
    val amountSubunits: Long,
    val expenseIds: List<String>,
)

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
        val expenseIds = lines.map { it.expenseId }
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
     */
    fun legs(cash: Map<String, Long>): List<NetLeg> =
        smaller.map { NetLeg(it.groupId, !viewerPays, it.amount, it.expenseIds) } +
            larger.mapNotNull { side ->
                val amount = cancelled.getValue(side.groupId) + (cash[side.groupId] ?: 0L).coerceAtLeast(0L)
                if (amount > 0) NetLeg(side.groupId, viewerPays, amount, side.expenseIds) else null
            }
}
