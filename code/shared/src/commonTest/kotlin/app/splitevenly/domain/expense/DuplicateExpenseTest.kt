package app.splitevenly.domain.expense

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DuplicateExpenseTest {
    private val today = "2026-11-25"

    private fun receipt(
        merchant: String? = "Nyama Mama",
        date: String? = "2026-11-24",
        total: Long = 9640,
        currency: String? = "USD",
    ) = ReceiptFingerprint(merchant, date, "21:15", total, currency)

    private fun expense(
        id: String = "e1",
        title: String = "Dinner at Nyama Mama",
        amount: Long = 9640,
        currency: String = "USD",
        date: String = "2026-11-24",
    ) = DuplicateCandidate(id, "g1", title, amount, currency, date, "Bob")

    @Test
    fun sameMerchantTotalAndDayMatches() {
        assertEquals("e1", findLikelyDuplicate(receipt(), listOf(expense()), today, "USD")?.expenseId)
    }

    @Test
    fun merchantNoiseWordsAndCaseDoNotMatter() {
        val hit = findLikelyDuplicate(receipt(merchant = "NYAMA MAMA LTD"), listOf(expense()), today, "USD")
        assertEquals("e1", hit?.expenseId)
    }

    @Test
    fun aDayEitherSideStillMatchesButTwoDoesNot() {
        assertEquals("e1", findLikelyDuplicate(receipt(), listOf(expense(date = "2026-11-25")), today, "USD")?.expenseId)
        assertEquals("e1", findLikelyDuplicate(receipt(), listOf(expense(date = "2026-11-23")), today, "USD")?.expenseId)
        assertNull(findLikelyDuplicate(receipt(), listOf(expense(date = "2026-11-22")), today, "USD"))
    }

    @Test
    fun differentTotalOrCurrencyIsNotADuplicate() {
        assertNull(findLikelyDuplicate(receipt(), listOf(expense(amount = 9641)), today, "USD"))
        assertNull(findLikelyDuplicate(receipt(), listOf(expense(currency = "KES")), today, "USD"))
    }

    @Test
    fun titleWithoutTheMerchantIsNotADuplicate() {
        assertNull(findLikelyDuplicate(receipt(), listOf(expense(title = "Dinner")), today, "USD"))
    }

    @Test
    fun noMerchantMatchesOnlyTheExactDay() {
        val r = receipt(merchant = null)
        assertEquals("e1", findLikelyDuplicate(r, listOf(expense(title = "Dinner")), today, "USD")?.expenseId)
        assertNull(findLikelyDuplicate(r, listOf(expense(title = "Dinner", date = "2026-11-23")), today, "USD"))
    }

    @Test
    fun noReceiptDateFallsBackToToday() {
        val hit = findLikelyDuplicate(receipt(date = null), listOf(expense(date = "2026-11-25")), today, "USD")
        assertEquals("e1", hit?.expenseId)
    }

    @Test
    fun missingCurrencyUsesTheGroups() {
        assertEquals("e1", findLikelyDuplicate(receipt(currency = null), listOf(expense()), today, "USD")?.expenseId)
        assertNull(findLikelyDuplicate(receipt(currency = null), listOf(expense()), today, "KES"))
    }

    @Test
    fun aBillSavedInTheGroupCurrencyStillMatchesAForeignReceipt() {
        val hit = findLikelyDuplicate(receipt(currency = "KES"), listOf(expense(currency = "USD")), today, "USD")
        assertEquals("e1", hit?.expenseId)
    }

    @Test
    fun zeroTotalNeverMatches() {
        assertNull(findLikelyDuplicate(receipt(total = 0), listOf(expense(amount = 0)), today, "USD"))
    }

    @Test
    fun closestDateWins() {
        val far = expense(id = "far", date = "2026-11-25")
        val near = expense(id = "near", date = "2026-11-24")
        assertEquals("near", findLikelyDuplicate(receipt(), listOf(far, near), today, "USD")?.expenseId)
    }
}
