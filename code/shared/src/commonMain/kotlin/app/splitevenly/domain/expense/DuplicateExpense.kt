package app.splitevenly.domain.expense

import kotlinx.datetime.LocalDate
import kotlin.math.abs

/**
 * What a scanned receipt says about the expense it pays for. [date] is ISO ("2026-11-24") and already
 * checked by [trustedReceiptDate]; [time] is the printed "HH:MM". Amounts are subunits in [currency].
 */
data class ReceiptFingerprint(
    val merchant: String?,
    val date: String?,
    val time: String?,
    val totalSubunits: Long,
    val currency: String?,
)

/** An existing, non-deleted expense the new one might repeat. [groupId] differs for a one-time split's. */
data class DuplicateCandidate(
    val expenseId: String,
    val groupId: String,
    val title: String,
    val amountSubunits: Long,
    val currency: String,
    val expenseDate: String,
    val payerName: String?,
)

/** How many days apart a receipt and an expense can be and still be the same purchase (one is often entered the next morning). */
const val DUPLICATE_DAY_WINDOW = 1

// Words that say what kind of business it is, not which one, so they never decide a match on their own.
private val MerchantNoise =
    setOf("ltd", "inc", "llc", "co", "the", "and", "restaurant", "cafe", "bar", "grill", "shop", "store", "limited")

/**
 * The existing expense a receipt most likely repeats, or null. A match needs the same total in the
 * receipt's currency or the group's (a bill saves in the group's whatever the receipt says), an expense date within [DUPLICATE_DAY_WINDOW] days of the receipt's, and every distinctive word of the
 * merchant's name in the title ("NYAMA MAMA LTD" matches "Dinner at Nyama Mama"). A receipt with no
 * merchant matches only on the exact day. Expenses keep no time of day, so the printed time is never
 * compared; the closest date wins, then the first candidate (callers pass newest first).
 */
fun findLikelyDuplicate(
    receipt: ReceiptFingerprint,
    candidates: List<DuplicateCandidate>,
    today: String,
    groupCurrency: String,
): DuplicateCandidate? {
    if (receipt.totalSubunits <= 0) return null
    val currencies = setOfNotNull(receipt.currency?.takeIf { it.isNotBlank() }?.uppercase(), groupCurrency.uppercase())
    val day = parseDay(receipt.date) ?: parseDay(today) ?: return null
    val words = merchantWords(receipt.merchant)
    val window = if (words.isEmpty()) 0 else DUPLICATE_DAY_WINDOW
    return candidates
        .asSequence()
        .filter { it.amountSubunits == receipt.totalSubunits && it.currency.uppercase() in currencies }
        .mapNotNull { c -> parseDay(c.expenseDate)?.let { c to abs(it.toEpochDays() - day.toEpochDays()) } }
        .filter { (_, gap) -> gap <= window }
        .filter { (c, _) -> words.isEmpty() || tokens(c.title).containsAll(words) }
        .minByOrNull { (_, gap) -> gap }
        ?.first
}

private fun merchantWords(merchant: String?): Set<String> {
    val all = tokens(merchant.orEmpty())
    val distinctive = all.filterTo(HashSet()) { it !in MerchantNoise && it.length >= 2 }
    // "The Bar" is all noise; then the whole name is the name.
    return distinctive.ifEmpty { all }
}

private fun tokens(text: String): Set<String> =
    text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filterTo(HashSet()) { it.isNotEmpty() }

private fun parseDay(iso: String?): LocalDate? = iso?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
