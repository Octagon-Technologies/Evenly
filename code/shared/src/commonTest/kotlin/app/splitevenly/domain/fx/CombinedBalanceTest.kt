package app.splitevenly.domain.fx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CombinedBalanceTest {
    private val kesToUsd = 1 / 129.2

    @Test
    fun purityInDiani_kesLoanAndUsdAirbnb_showInUsd() {
        // Purity owes $39.20 (USD); the viewer owes KSh 193,833 (KES).
        val b = combineBalance(mapOf("USD" to 3_920L), mapOf("KES" to 19_383_300L), "USD", mapOf("KES" to kesToUsd))
        assertEquals(150_026L, b.youOweSubunits) // KSh 193,833 = $1,500.26
        assertEquals(3_920L, b.theyOweSubunits)
        assertEquals(-146_106L, b.totalSubunits) // viewer owes $1,461.06
        assertEquals(listOf("KES"), b.foreign.map { it.currency })
    }

    @Test
    fun sameBalance_showInKes_convertsTheUsdSideInstead() {
        val b = combineBalance(mapOf("USD" to 3_920L), mapOf("KES" to 19_383_300L), "KES", mapOf("USD" to 129.2))
        assertEquals(19_383_300L, b.youOweSubunits)
        assertEquals(506_464L, b.theyOweSubunits) // $39.20 = KSh 5,064.64
        assertEquals(-18_876_836L, b.totalSubunits)
    }

    @Test
    fun eachSideConvertsOnce_andSidesReconcile() {
        // Both ways in EUR: each side converts once, so the total is what Settle up asks for.
        val b = combineBalance(mapOf("EUR" to 1_001L), mapOf("EUR" to 334L), "USD", mapOf("EUR" to 1.0833))
        assertEquals(convertSubunits(1_001L, 1.0833) - convertSubunits(334L, 1.0833), b.totalSubunits)
        assertEquals(b.totalSubunits, b.theyOweSubunits - b.youOweSubunits)
    }

    @Test
    fun currencyWithNoRate_isLeftOutAndListedOnItsOwn() {
        val b = combineBalance(mapOf("MGA" to 4_000_000L, "USD" to 1_000L), emptyMap(), "USD", emptyMap())
        assertEquals(1_000L, b.totalSubunits)
        assertEquals(listOf(CurrencyPart("MGA", 4_000_000L, null, null)), b.unconverted)
    }

    @Test
    fun evenCurrency_staysOutOfUnconverted() {
        val b = combineBalance(mapOf("MGA" to 500L), mapOf("MGA" to 500L), "USD", emptyMap())
        assertTrue(b.isEmpty)
    }

    @Test
    fun displayCurrency_rememberedThenSharedGroupThenFallback() {
        assertEquals("KES", displayCurrencyFor("KES", listOf("USD"), "EUR"))
        assertEquals("USD", displayCurrencyFor(null, listOf("USD", "USD"), "EUR"))
        assertEquals("EUR", displayCurrencyFor(null, listOf("USD", "KES"), "EUR"))
    }

    @Test
    fun convertSideAddsUpToTheSideConvertedOnce() {
        val amounts = listOf(4_000L, 4_200L, 20_000L, 340_000L, 2_140L)
        val rate = 130.38
        val lines = convertSide(amounts, rate)
        assertEquals(convertSubunits(amounts.sum(), rate), lines.sum())
        amounts.zip(lines).forEach { (a, l) -> assertTrue(kotlin.math.abs(l - convertSubunits(a, rate)) <= 1) }
    }

    @Test
    fun theTotalIsTheDifferenceOfTheConvertedSides() {
        val b = combineBalance(mapOf("USD" to 370_340L), mapOf("USD" to 125_000L), "KES", mapOf("USD" to 130.38))
        assertEquals(convertSubunits(370_340, 130.38), b.theyOweSubunits)
        assertEquals(convertSubunits(125_000, 130.38), b.youOweSubunits)
        assertEquals(b.theyOweSubunits - b.youOweSubunits, b.totalSubunits)
    }
}
