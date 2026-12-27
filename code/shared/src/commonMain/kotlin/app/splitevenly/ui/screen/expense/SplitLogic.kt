package app.splitevenly.ui.screen.expense

import app.splitevenly.allocate
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.expense.ExpenseWithShares
import app.splitevenly.domain.group.Member
import kotlin.math.roundToLong

/**
 * The four ways an expense can be split (design/src/screens-addexpense.jsx). [label] is the segmented-
 * control caption; [wire] is the value persisted in `expense.split_mode` (and read back by the detail
 * screen). The order matches the design's segmented control.
 */
enum class SplitMode(
    val label: String,
    val wire: String,
) {
    Even("Even", "EVEN"),
    Share("Share", "SHARE"),
    Percent("%", "PERCENT"),
    Exact("Exact", "EXACT"),
    ;

    companion object {
        fun fromLabel(label: String): SplitMode = entries.firstOrNull { it.label == label } ?: Even

        fun fromWire(wire: String): SplitMode = entries.firstOrNull { it.wire == wire } ?: Even

        val labels: List<String> get() = entries.map { it.label }
    }
}

/**
 * The split a brand-new expense starts in: the method of the group's last expense, plus its percentages
 * when that was a percentage split. The screen keeps the percentages only while the selected people match
 * their keys; any other set re-seeds an even split ([DivideSplitState.seed]).
 *
 * Share and Exact can't be picked on a new expense, and a bill (`ITEMIZED`) depends on its receipt, so
 * those fall back to Even.
 */
data class RememberedSplit(
    val mode: SplitMode,
    val percentText: Map<String, String> = emptyMap(),
)

fun rememberedSplitOf(last: ExpenseWithShares?): RememberedSplit {
    if (last == null || SplitMode.fromWire(last.expense.splitMode) != SplitMode.Percent) return RememberedSplit(SplitMode.Even)
    val percents = last.shares.mapNotNull { s -> s.sharePercentage?.let { s.userId.value to formatPercent(it) } }.toMap()
    return if (percents.isEmpty()) RememberedSplit(SplitMode.Even) else RememberedSplit(SplitMode.Percent, percents)
}

/**
 * Who starts ticked on a brand-new expense: the people on the group's last one, plus anyone that expense
 * could not have left out on purpose. That is everyone who joined after the newest expense was created, and
 * [me] until I have added one here, since someone logging their first bill was almost always part of it.
 *
 * [newestFirst] is ordered by bill date, so the newest by creation is looked up separately: a backdated
 * expense must not make an existing member look new. Falls back to everyone when nobody from the last
 * expense is still in the group.
 */
fun startingParticipants(
    members: List<Member>,
    newestFirst: List<ExpenseWithShares>,
    me: UserId?,
): Set<String> {
    val everyone = members.mapTo(LinkedHashSet()) { it.userId.value }
    val lastPeople = newestFirst.firstOrNull()?.shares.orEmpty().map { it.userId.value }.filter { it in everyone }
    if (lastPeople.isEmpty()) return everyone
    val newestCreatedAt = newestFirst.maxOf { it.expense.createdAt }
    val joinedSince = members.filter { it.joinedAt > newestCreatedAt }.map { it.userId.value }
    val firstOfMine = me?.value?.takeIf { it in everyone && newestFirst.none { e -> e.expense.createdBy == me } }
    return lastPeople.toSet() + joinedSince + listOfNotNull(firstOfMine)
}

/**
 * Initial values for the add-expense screen when re-opening an existing expense to edit (the route
 * builds this from `ExpenseWithShares`). The maps only carry entries for the active [mode]; the screen
 * seeds its own state from them so the editor re-renders the exact split the user last saved.
 */
data class AddExpensePrefill(
    val amountSubunits: Long,
    val title: String,
    val payerUserId: String,
    val selectedUserIds: Set<String>,
    val mode: SplitMode,
    val shareUnits: Map<String, Int> = emptyMap(),
    val percentText: Map<String, String> = emptyMap(),
    val exactText: Map<String, String> = emptyMap(),
    val categoryId: String? = null,
    /** The bill's calendar date, ISO-8601. */
    val expenseDate: String? = null,
)

/**
 * The owed-subunits map for one expense, the single source of truth shared by the live preview (the
 * add-expense screen) and persistence (the route) — so what's displayed is exactly what's saved.
 *
 * EVEN/SHARE/PERCENT delegate to the largest-remainder [allocate] (D-28) so the result always sums to
 * [totalSubunits]; EXACT is a pass-through of the user's amounts (the screen gates Save until they sum
 * to the total, AC-INV-001). Returns an empty map when there's nothing to split.
 */
fun splitOwed(
    mode: SplitMode,
    totalSubunits: Long,
    ids: List<String>,
    units: Map<String, Int> = emptyMap(),
    percents: Map<String, Double> = emptyMap(),
    exact: Map<String, Long> = emptyMap(),
): Map<String, Long> {
    if (ids.isEmpty() || totalSubunits <= 0) return emptyMap()
    return when (mode) {
        SplitMode.Even -> {
            alloc(totalSubunits, ids.map { it to 1L })
        }

        SplitMode.Share -> {
            val weights = ids.map { it to (units[it] ?: 1).coerceAtLeast(0).toLong() }
            if (weights.sumOf { it.second } <= 0L) emptyMap() else alloc(totalSubunits, weights)
        }

        SplitMode.Percent -> {
            // 4-decimal precision: percentage × 10_000 = integer weight (AC-M2-004).
            val weights = ids.map { it to ((percents[it] ?: 0.0) * 10_000).roundToLong() }
            if (weights.sumOf { it.second } <= 0L) emptyMap() else alloc(totalSubunits, weights)
        }

        SplitMode.Exact -> {
            ids.associateWith { (exact[it] ?: 0L).coerceAtLeast(0L) }
        }
    }
}

private fun alloc(
    total: Long,
    weights: List<Pair<String, Long>>,
): Map<String, Long> = allocate(total, weights.map { (id, w) -> UserId(id) to w }).mapKeys { it.key.value }

/** One participant's computed owed amount plus the raw input that produced it (for re-rendering). */
data class SplitShareInput(
    val userId: String,
    val owedSubunits: Long,
    val units: Int? = null,
    val percent: Double? = null,
    val exactSubunits: Long? = null,
)

/** Everything the add-expense screen emits on Save; the route maps it straight onto `NewExpense`. */
data class AddExpenseSubmit(
    val amountSubunits: Long,
    val title: String,
    val payerUserId: String,
    val mode: SplitMode,
    val shares: List<SplitShareInput>,
    val currency: String,
    val categoryId: String? = null,
    /** ISO-8601 calendar date; the editor defaults it to today. */
    val expenseDate: String,
)

/** Sum of typed percentages in hundredths-of-a-percent (so an exact 100% reads as `10_000`). */
fun percentTotalScaled(
    ids: List<String>,
    percents: Map<String, Double>,
): Long = ids.sumOf { ((percents[it] ?: 0.0) * 100).roundToLong() }

/** Sum of the typed exact amounts (subunits). */
fun exactTotalSubunits(
    ids: List<String>,
    exact: Map<String, Long>,
): Long = ids.sumOf { exact[it] ?: 0L }

/**
 * An even split in whole percentages, summing to exactly 100: 34, 33, 33 for three people. The leftover
 * points go to the first ids, so the order the screen lists people in decides who carries them.
 */
fun evenWholePercents(ids: List<String>): Map<String, Double> {
    if (ids.isEmpty()) return emptyMap()
    val per = 100 / ids.size
    val extra = 100 % ids.size
    return ids.mapIndexed { i, id -> id to (per + if (i < extra) 1 else 0).toDouble() }.toMap()
}

/** A percentage as people type it: "60" for a whole number, two decimals only for a legacy split that has them. */
fun formatPercent(value: Double): String {
    val scaled = (value * 100).roundToLong()
    return if (scaled % 100 == 0L) (scaled / 100).toString() else format2dp(value)
}

/**
 * Keeps a percentage field to a whole number from 0 to 100. Anything after a decimal point is dropped, so
 * editing an older "33.33" lands on "33" rather than "3333".
 */
internal fun sanitizeWholePercent(text: String): String {
    val whole =
        text
            .substringBefore('.')
            .filter { it.isDigit() }
            .take(3)
            .trimStart('0')
    val n = whole.toIntOrNull() ?: return if (text.startsWith("0")) "0" else ""
    return n.coerceAtMost(100).toString()
}

/** Two-decimal formatter (no platform `String.format` in commonMain). For non-negative values. */
fun format2dp(value: Double): String {
    val scaled = (value * 100).roundToLong()
    val whole = scaled / 100
    val frac = (scaled % 100).let { if (it < 0) -it else it }
    return "$whole.${if (frac < 10) "0$frac" else "$frac"}"
}

/** Keep only digits and a single decimal point (for the inline %/Exact fields). */
internal fun sanitizeDecimal(text: String): String {
    val filtered = text.filter { it.isDigit() || it == '.' }
    val dot = filtered.indexOf('.')
    return if (dot < 0) filtered else filtered.substring(0, dot + 1) + filtered.substring(dot + 1).replace(".", "")
}

internal fun parsePercent(text: String?): Double {
    val cleaned = text?.trim().orEmpty()
    if (cleaned.isEmpty()) return 0.0
    return cleaned.toDoubleOrNull() ?: 0.0
}

internal fun parseAmountSubunits(text: String): Long {
    val cleaned = text.replace(",", "").trim()
    if (cleaned.isEmpty()) return 0
    val value = cleaned.toDoubleOrNull() ?: return 0
    return (value * 100.0).roundToLong()
}

/** Even split with largest-remainder distribution (first `rem` ids get +1 subunit). Sums to total. */
internal fun evenSplit(
    totalSubunits: Long,
    ids: List<String>,
): Map<String, Long> {
    if (ids.isEmpty() || totalSubunits <= 0) return emptyMap()
    val base = totalSubunits / ids.size
    val rem = (totalSubunits % ids.size).toInt()
    return ids.mapIndexed { i, id -> id to (base + if (i < rem) 1L else 0L) }.toMap()
}
