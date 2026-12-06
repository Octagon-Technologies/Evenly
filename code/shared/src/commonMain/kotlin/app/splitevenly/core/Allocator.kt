package app.splitevenly

import app.splitevenly.core.id.UserId

/**
 * Largest-remainder allocator (03-business-rules.md §1.2, D-28).
 *
 * Sorts internally — callers pass weights in any order and get the same result.
 * Tiebreak on equal fractional remainders: UserId.value ascending (UUIDv7 is
 * time-ordered, so smallest value = longest-tenured member).
 */
fun allocate(totalSubunits: Long, weights: List<Pair<UserId, Long>>): Map<UserId, Long> {
    require(weights.isNotEmpty())
    val totalWeight = weights.sumOf { it.second }
    require(totalWeight > 0)

    data class Entry(val id: UserId, val base: Long, val frac: Long)

    val entries = weights.map { (id, w) ->
        val (base, frac) = mulDivRem(totalSubunits, w, totalWeight)
        Entry(id, base, frac)
    }
    val remainder = totalSubunits - entries.sumOf { it.base }

    val sorted = entries.sortedWith(
        compareByDescending<Entry> { it.frac }.thenBy { it.id.value }
    )

    return sorted.mapIndexed { i, e ->
        e.id to (e.base + if (i < remainder) 1L else 0L)
    }.toMap()
}

/**
 * `a * b / c` and `a * b % c`, truncated toward zero exactly like Long `/` and `rem`, without overflowing.
 *
 * `total * weight` passes Long.MAX_VALUE for real inputs (a $40M bill at weight 4e9 wrapped one share to a
 * negative amount; docs/release/codex-audit-2026-11-30.md finding 5), and commonMain has no BigInteger, so an
 * overflowing product is formed as 128 bits and long-divided. The quotient fits in a Long whenever
 * |b| <= c, which holds for a weight against the sum of all weights.
 */
internal fun mulDivRem(a: Long, b: Long, c: Long): Pair<Long, Long> {
    require(c > 0)
    val negative = (a < 0) != (b < 0)
    val ua = if (a < 0) (-a).toULong() else a.toULong()
    val ub = if (b < 0) (-b).toULong() else b.toULong()
    val (q, r) = if (ua == 0uL || ub <= ULong.MAX_VALUE / ua) {
        val p = ua * ub
        (p / c.toULong()) to (p % c.toULong())
    } else {
        divide128(mul128(ua, ub), c.toULong())
    }
    val quotient = q.toLong()
    val remainder = r.toLong()
    return if (negative) -quotient to -remainder else quotient to remainder
}

private const val LOW32 = 0xFFFF_FFFFuL

/** The full 128-bit product as (high, low). */
private fun mul128(a: ULong, b: ULong): Pair<ULong, ULong> {
    val aLo = a and LOW32
    val aHi = a shr 32
    val bLo = b and LOW32
    val bHi = b shr 32
    val ll = aLo * bLo
    val lh = aLo * bHi
    val hl = aHi * bLo
    val hh = aHi * bHi
    val mid = (ll shr 32) + (lh and LOW32) + (hl and LOW32)
    val low = (ll and LOW32) or (mid shl 32)
    val high = hh + (lh shr 32) + (hl shr 32) + (mid shr 32)
    return high to low
}

/** Bitwise long division of a 128-bit value by [d] < 2^63; returns the low 64 bits of the quotient and the remainder. */
private fun divide128(n: Pair<ULong, ULong>, d: ULong): Pair<ULong, ULong> {
    val (high, low) = n
    var rem = 0uL
    var quotient = 0uL
    for (i in 127 downTo 0) {
        val bit = if (i >= 64) (high shr (i - 64)) and 1uL else (low shr i) and 1uL
        rem = (rem shl 1) or bit
        if (rem >= d) {
            rem -= d
            if (i < 64) quotient = quotient or (1uL shl i)
        }
    }
    return quotient to rem
}
