package app.splitevenly.domain.people

/** One group a cross-group payment can go to. */
data class SplitTarget(
    val groupId: String,
    val balanceSubunits: Long,
    /** ISO day of the oldest unpaid expense. */
    val oldestDate: String,
)

/** The default split: clear the group with the oldest unpaid expense first, then the next. */
fun oldestFirst(
    paidSubunits: Long,
    targets: List<SplitTarget>,
): Map<String, Long> {
    var left = paidSubunits.coerceAtLeast(0L)
    val out = linkedMapOf<String, Long>()
    for (t in targets.sortedWith(compareBy<SplitTarget> { it.oldestDate }.thenBy { it.groupId })) {
        val take = minOf(left, t.balanceSubunits.coerceAtLeast(0L))
        out[t.groupId] = take
        left -= take
    }
    return out
}
