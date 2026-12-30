package app.splitevenly.domain.fx

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SplitCommonTest {
    @Test
    fun theSavedCurrencyLeadsThenTheCommonOnes() {
        val (common, others) = splitCommon(CurrencyNames.all, "AMD")
        assertEquals(listOf("AMD") + CommonCurrencies, common.map { it.code })
        assertTrue(others.none { it in common })
        assertEquals(CurrencyNames.all.size, common.size + others.size)
    }

    @Test
    fun aCommonSavedCurrencyIsListedOnce() {
        assertEquals("KES", splitCommon(CurrencyNames.all, "KES").first.first().code)
        assertEquals(CommonCurrencies.size, splitCommon(CurrencyNames.all, "KES").first.size)
    }
}
