package app.splitevenly.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class MoneyFormatTest {
    @Test
    fun wholeYenShowsNoCents() {
        assertEquals("¥4,070", moneySubunits(407_000, "JPY"))
        assertEquals("¥0", moneySubunits(0, "JPY"))
        assertEquals("¥100", moneySubunits(10_000, "jpy"))
    }

    @Test
    fun aFractionOfAYenStaysVisible() {
        assertEquals("¥33.34", moneySubunits(3_334, "JPY"))
    }

    @Test
    fun otherCurrenciesKeepTwoDecimals() {
        assertEquals("$4,070.00", moneySubunits(407_000, "USD"))
        assertEquals("¥4,070.00", moneySubunits(407_000, "CNY"))
    }
}
