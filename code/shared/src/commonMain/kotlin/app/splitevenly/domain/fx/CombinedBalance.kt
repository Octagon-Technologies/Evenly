package app.splitevenly.domain.fx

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
 * **Net each currency first, convert once.** The total is `Σ convert(net per currency)`, the same rounding
 * `observeBalances` and the Settle sheet use, so Home, the People list and the person's page agree to the
 * subunit. The two sides are then built around it: the smaller side of each currency converts on its own and
 * the larger side is the net plus that, so the sides add back to the total instead of drifting by a rounding.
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
        val netConverted = convertSubunits(net, rate)
        val smaller = convertSubunits(minOf(they, you), rate)
        if (net >= 0) {
            theySide += netConverted + smaller
            youSide += smaller
        } else {
            youSide += -netConverted + smaller
            theySide += smaller
        }
        if (they != 0L || you != 0L) converted += CurrencyPart(currency, net, rate, netConverted)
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
 * Which currency to show someone's balance in: the one last picked for them, else the group's when the page is
 * filtered to one group (or every group they share uses the same one), else [fallback].
 */
fun displayCurrencyFor(
    remembered: String?,
    groupCurrencies: Collection<String>,
    fallback: String,
): String = remembered ?: groupCurrencies.distinct().singleOrNull() ?: fallback
