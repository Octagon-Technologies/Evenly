package app.splitevenly.domain.settlement

/**
 * Money [fromUserId] gave [toUserId] beyond what they owed in [groupId]. Until a bill uses it up, [toUserId]
 * owes it back, so a leftover reads as a debt in the other direction.
 */
data class ExtraMoney(
    val groupId: String,
    val fromUserId: String,
    val toUserId: String,
    val currency: String,
    val amountSubunits: Long,
    /** ISO day of the newest payment or bill behind it. */
    val day: String = "",
)

/** One share as payments left it. A negative [remainingSubunits] was paid past what is owed now. */
data class ShareDebt(
    val shareId: String,
    val groupId: String,
    val debtorUserId: String,
    val creditorUserId: String,
    val currency: String,
    val expenseDate: String,
    val expenseId: String,
    val remainingSubunits: Long,
)

/** The outcome of [spreadExtra]. */
class SpreadExtra(
    /** What each share still needs once extra money has been used. Never negative. */
    val remainingByShare: Map<String, Long>,
    /** How much of each share extra money paid. Shares it didn't touch are absent. */
    val coveredByShare: Map<String, Long>,
    /** What no bill has used yet. At most one direction per group, pair and currency. */
    val left: List<ExtraMoney>,
)

/**
 * Uses [extras] on the payer's own [shares], oldest bill first (`docs/features/overpayments.md`).
 *
 * Worked out on every read and never written down. That is what gives the money back when a bill it covered
 * is deleted, and keeps two phones from spending it twice. A share paid past what it now owes adds its excess.
 *
 * Extra stays inside its group, pair and currency. The two directions cancel first, so paying someone's extra
 * back is an ordinary payment the other way.
 */
fun spreadExtra(
    shares: List<ShareDebt>,
    extras: List<ExtraMoney>,
): SpreadExtra {
    data class Pool(
        val groupId: String,
        val currency: String,
        val pair: Set<String>,
    )
    val overpaid =
        shares.filter { it.remainingSubunits < 0L }.map {
            ExtraMoney(it.groupId, it.debtorUserId, it.creditorUserId, it.currency, -it.remainingSubunits, it.expenseDate)
        }
    val pools =
        (extras + overpaid)
            .filter { it.amountSubunits > 0L && it.fromUserId != it.toUserId }
            .groupBy { Pool(it.groupId, it.currency, setOf(it.fromUserId, it.toUserId)) }
            .mapValues { (_, all) ->
                val from = all.first().fromUserId
                val net = all.sumOf { if (it.fromUserId == from) it.amountSubunits else -it.amountSubunits }
                val side = all.filter { (it.fromUserId == from) == (net > 0L) }.ifEmpty { all }
                side.first().copy(amountSubunits = if (net > 0L) net else -net, day = side.maxOf { it.day })
            }.toMutableMap()
    val remaining = mutableMapOf<String, Long>()
    val covered = mutableMapOf<String, Long>()
    for (s in shares.sortedWith(compareBy<ShareDebt> { it.expenseDate }.thenBy { it.expenseId }.thenBy { it.shareId })) {
        val owed = s.remainingSubunits.coerceAtLeast(0L)
        val key = Pool(s.groupId, s.currency, setOf(s.debtorUserId, s.creditorUserId))
        val pool = pools[key]?.takeIf { it.fromUserId == s.debtorUserId }
        val used = minOf(owed, pool?.amountSubunits ?: 0L)
        remaining[s.shareId] = owed - used
        if (pool != null && used > 0L) {
            covered[s.shareId] = used
            pools[key] = pool.copy(amountSubunits = pool.amountSubunits - used)
        }
    }
    return SpreadExtra(remaining, covered, pools.values.filter { it.amountSubunits > 0L })
}
