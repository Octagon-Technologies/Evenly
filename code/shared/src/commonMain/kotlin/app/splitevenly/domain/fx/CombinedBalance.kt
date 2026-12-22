package app.splitevenly.domain.fx

import app.splitevenly.allocate
import app.splitevenly.core.id.UserId

/**
 * One currency of a balance between the viewer and someone else. Signed amounts: positive means they owe the
 * viewer, negative means the viewer owes them. [rate] turns [currency] into the target currency; it is null
 * (and [convertedSubunits] with it) when there is no rate.
 */
data class CurrencyPart(
    val currency: String,
    val netSubunits: Long,
    val rate: Double?,
    val convertedSubunits: Long?,
)

/**
 * A balance shown in one currency ([target]), at today's rate (owner call, 2026-12-22). Every amount stays stored
 * in its own currency; this is a view. [totalSubunits] is signed like [CurrencyPart.netSubunits], and the two
 * sides always reconcile: `theyOweSubunits - youOweSubunits == totalSubunits`. Currencies with no rate are left
 * out of all three and listed in [unconverted], so the screen can show them on their own.
 */
data class CombinedBalance(
    val target: String,
    val totalSubunits: Long,
    val theyOweSubunits: Long,
    val youOweSubunits: Long,
    val converted: List<CurrencyPart>,
    val unconverted: List<CurrencyPart>,
) {
    /** Converted parts that needed a rate (not the target currency itself): the ones the screen names. */
    val foreign: List<CurrencyPart> get() = converted.filter { it.currency != target }

    val isEmpty: Boolean get() = totalSubunits == 0L && unconverted.isEmpty()
}

/**
 * Combines what someone owes the viewer ([theyOwe]) and what the viewer owes them ([youOwe]), each per currency
 * and before netting, into one figure in [target].
 *
 * **Each side of each currency converts once, and the total is their difference.** Settle up asks for exactly
 * this figure: it splits each converted side across its lines with `allocate`, so the lines add up to the side
 * and the payment to the total, to the subunit. Converting the net instead would read a subunit away from what
 * Settle asks for whenever the two sides round in opposite directions.
 */
fun combineBalance(
    theyOwe: Map<String, Long>,
    youOwe: Map<String, Long>,
    target: String,
    rates: Map<String, Double>,
): CombinedBalance {
    val converted = mutableListOf<CurrencyPart>()
    val unconverted = mutableListOf<CurrencyPart>()
    var theySide = 0L
    var youSide = 0L
    for (currency in (theyOwe.keys + youOwe.keys).sorted()) {
        val they = theyOwe[currency] ?: 0L
        val you = youOwe[currency] ?: 0L
        val net = they - you
        val rate = if (currency.equals(target, ignoreCase = true)) 1.0 else rates[currency]
        if (rate == null) {
            if (net != 0L) unconverted += CurrencyPart(currency, net, null, null)
            continue
        }
        val theyConverted = convertSubunits(they, rate)
        val youConverted = convertSubunits(you, rate)
        theySide += theyConverted
        youSide += youConverted
        if (they != 0L || you != 0L) converted += CurrencyPart(currency, net, rate, theyConverted - youConverted)
    }
    return CombinedBalance(
        target = target,
        totalSubunits = theySide - youSide,
        theyOweSubunits = theySide,
        youOweSubunits = youSide,
        converted = converted.sortedByDescending { kotlin.math.abs(it.convertedSubunits ?: 0L) },
        unconverted = unconverted.sortedByDescending { kotlin.math.abs(it.netSubunits) },
    )
}

/**
 * [amounts] (one side of one currency) converted at [rate] so they add up to that side converted once, the figure
 * [combineBalance] shows. Each line is the converted side split by the largest-remainder allocator, so no line
 * drifts more than a subunit from converting it alone.
 */
fun convertSide(
    amounts: List<Long>,
    rate: Double,
): List<Long> {
    if (amounts.isEmpty()) return emptyList()
    val total = convertSubunits(amounts.sum(), rate)
    if (amounts.sum() <= 0L) return amounts.map { convertSubunits(it, rate) }
    val keys = amounts.indices.map { UserId(it.toString().padStart(6, '0')) }
    val split = allocate(total, keys.zip(amounts))
    return keys.map { split.getValue(it) }
}

/**
 * Which currency to show someone's balance in: the one last picked for them, else the group's when the page is
 * filtered to one group (or every group they share uses the same one), else [fallback].
 */
fun displayCurrencyFor(
    remembered: String?,
    groupCurrencies: Collection<String>,
    fallback: String,
): String = remembered ?: groupCurrencies.distinct().singleOrNull() ?: fallback
