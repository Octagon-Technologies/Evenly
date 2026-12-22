package app.splitevenly.domain.settlement

import app.splitevenly.domain.fx.convertSubunits
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConvertedAllocationTest {
    private val kesToUsd = 0.0077

    @Test
    fun clearsEachShareInItsOwnCurrency() {
        val shares =
            listOf(
                ConvertibleShare("usd", "USD", 150_026),
                ConvertibleShare("kes", "KES", 2_000_000, kesToUsd),
            )
        val total = 150_026 + convertSubunits(2_000_000, kesToUsd)
        val out = allocateConverted(total, shares)
        assertEquals(listOf(150_026L, 2_000_000L), out.map { it.appliedSubunits })
        assertEquals(total, out.sumOf { it.inPaymentSubunits })
        assertEquals(listOf(null, kesToUsd), out.map { it.rate })
    }

    @Test
    fun partPaysTheLastShareConvertedBack() {
        // KES cash paying a USD share at 130.38 KES to the dollar.
        val out = allocateConverted(1_000_000, listOf(ConvertibleShare("usd", "USD", 150_026, 130.38)))
        assertEquals(7_670L, out.single().appliedSubunits)
        assertEquals(1_000_000L, out.single().inPaymentSubunits)
    }

    @Test
    fun oldestFirstStopsWhenTheCashRunsOut() {
        val shares =
            listOf(
                ConvertibleShare("a", "KES", 100_000, kesToUsd),
                ConvertibleShare("b", "KES", 100_000, kesToUsd),
            )
        val out = allocateConverted(convertSubunits(100_000, kesToUsd), shares)
        assertEquals(listOf("a"), out.map { it.shareId })
    }

    @Test
    fun skipsSharesWithNothingLeft() {
        val out = allocateConverted(500, listOf(ConvertibleShare("z", "KES", 0, kesToUsd), ConvertibleShare("u", "USD", 500)))
        assertEquals(listOf("u"), out.map { it.shareId })
    }

    @Test
    fun everyPartialPaymentLandsInsideTheServerSlack() {
        // save_payment refuses a payment whose converted allocations miss it by more than conversionSlack.
        for (rate in listOf(0.0077, 0.92, 1.0, 1.37, 130.38, 3_900.0)) {
            for (cash in listOf(1L, 7L, 999L, 12_345L, 1_000_000L)) {
                val out = allocateConverted(cash, listOf(ConvertibleShare("s", "X", Long.MAX_VALUE / 1_000_000, rate)))
                // Cash worth under half a subunit of the share's currency cannot be recorded at all.
                if (out.isEmpty()) {
                    assertTrue(cash < rate, "rate $rate cash $cash allocated nothing")
                    continue
                }
                val worth = out.sumOf { convertSubunits(it.appliedSubunits, rate) }
                assertTrue(abs(worth - cash) <= conversionSlack(out.mapNotNull { it.rate }), "rate $rate cash $cash: $worth")
            }
        }
    }

    @Test
    fun sameCurrencyHasNoSlack() {
        assertEquals(0L, conversionSlack(emptyList()))
        assertEquals(2L, conversionSlack(listOf(kesToUsd)))
        assertEquals(67L, conversionSlack(listOf(130.38)))
    }
}
