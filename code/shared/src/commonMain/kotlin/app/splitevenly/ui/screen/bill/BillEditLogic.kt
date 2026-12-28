package app.splitevenly.ui.screen.bill

import app.splitevenly.domain.expense.perUnitSubunits
import app.splitevenly.ui.components.wholeCurrency

/** Which price the user is entering — the per-unit ("each") or the whole-line ("total"). */
enum class PriceDriver { EACH, TOTAL }

/**
 * One editable line in the bill editor. [id] is null for a freshly-added line. The line's **total** is
 * the source of truth ([totalText]); [eachText] is the per-unit mirror. You can type either — the other
 * derives — and [driver] records which one you last touched (so a quantity change recomputes the other).
 */
data class EditBillItemUi(
    val id: String?,
    val label: String,
    val quantity: Int,
    val eachText: String,
    val totalText: String,
    val driver: PriceDriver = PriceDriver.TOTAL,
)

/** Bills are stored in hundredths for every currency. Never round-trip a receipt through Double. */
internal fun subunitsToText(subunits: Long): String =
    if (subunits == 0L) "" else "${subunits / 100}.${(subunits % 100).toString().padStart(2, '0')}"

private fun parsePrice(raw: String): Long? {
    val text = raw.trim()
    val whole = text.substringBefore('.')
    val fraction = text.substringAfter('.', "")
    if (whole.isEmpty() && fraction.isEmpty()) return 0L
    if (whole.any { !it.isDigit() } || fraction.any { !it.isDigit() }) return null
    // Preserve the old parser's nearest-cent rounding for imported text with extra digits.
    val cents = (whole + fraction.take(2).padEnd(2, '0')).toLongOrNull() ?: return null
    return if ((fraction.getOrNull(2) ?: '0') < '5') cents else cents.takeIf { it < Long.MAX_VALUE }?.plus(1)
}

private val groupedPrice = Regex("""[0-9]{1,3}(,[0-9]{3})+(\.[0-9]{0,2})?""")

/** Accept pasted grouped figures and decimal-comma keyboards without turning 5,50 into 550. */
internal fun priceInput(raw: String, whole: Boolean): String? {
    val text = when {
        ',' !in raw -> raw
        groupedPrice.matches(raw) -> raw.replace(",", "")
        '.' !in raw && raw.count { it == ',' } == 1 -> raw.replace(',', '.')
        else -> return null
    }
    if (whole && '.' in text || text.substringAfter('.', "").length > 2) return null
    return text.takeIf { it == it.trim() && parsePrice(it) != null }
}

fun priceToSubunits(text: String): Long {
    val raw = text.trim()
    return parsePrice(if (',' in raw) priceInput(raw, whole = false) ?: return 0L else raw) ?: 0L
}

/** Omit redundant decimals only. A fractional legacy price must remain visible and editable. */
internal fun receiptPrice(subunits: Long, currency: String): String {
    val digits = subunits.toString().removePrefix("-").padStart(3, '0')
    val whole = digits.dropLast(2).reversed().chunked(3).joinToString(",").reversed()
    val fraction = digits.takeLast(2)
    val sign = if (subunits < 0) "−" else ""
    return if (wholeCurrency(currency) && fraction == "00") "$sign$whole" else "$sign$whole.$fraction"
}

/** A derived amount is only a preview. For whole yen, show the closest yen without changing the total. */
internal fun receiptEach(total: Long, quantity: Int, currency: String): String {
    val whole = wholeCurrency(currency) && total % 100L == 0L
    val each = if (whole) perUnitSubunits(total / 100, quantity) * 100 else roundedEach(total, quantity)
    return receiptPrice(each, currency)
}

private fun roundedEach(total: Long, quantity: Int): Long {
    if (quantity <= 1) return total
    if (total <= Long.MAX_VALUE - quantity / 2) return perUnitSubunits(total, quantity)
    // At the upper limit, round the remainder separately to avoid overflowing the addition.
    return total / quantity + perUnitSubunits(total % quantity, quantity)
}

/** Build an editor line from its line total, deriving the per-unit mirror (used by scan + existing bills). */
fun editBillItemUi(
    id: String?,
    label: String,
    quantity: Int,
    lineTotalSubunits: Long,
): EditBillItemUi =
    EditBillItemUi(
        id = id,
        label = label,
        quantity = quantity,
        eachText = subunitsToText(roundedEach(lineTotalSubunits, quantity)),
        totalText = subunitsToText(lineTotalSubunits),
        driver = PriceDriver.TOTAL,
    )

/** A quantity edit follows the last input, never a rounded preview. */
internal fun EditBillItemUi.withEach(text: String): EditBillItemUi {
    val each = parsePrice(text) ?: return this
    if (quantity < 1 || each > Long.MAX_VALUE / quantity) return this
    return copy(eachText = text, totalText = subunitsToText(each * quantity), driver = PriceDriver.EACH)
}

internal fun EditBillItemUi.withTotal(text: String): EditBillItemUi {
    val total = parsePrice(text) ?: return this
    return copy(totalText = text, eachText = subunitsToText(roundedEach(total, quantity)), driver = PriceDriver.TOTAL)
}

internal fun EditBillItemUi.withQuantity(raw: Int): EditBillItemUi {
    val qty = raw.coerceAtLeast(1)
    return if (driver == PriceDriver.EACH) {
        val each = priceToSubunits(eachText)
        if (each > Long.MAX_VALUE / qty) this else copy(quantity = qty, totalText = subunitsToText(each * qty))
    } else {
        copy(quantity = qty, eachText = subunitsToText(roundedEach(priceToSubunits(totalText), qty)))
    }
}

/** An item row with both a name and a non-zero price: the only kind auto-save writes as typed. */
fun EditBillItemUi.isComplete(): Boolean = label.trim().isNotEmpty() && priceToSubunits(totalText) > 0L

/** A row the user never touched (no name, no price). Dropped silently, since nothing is lost. */
fun EditBillItemUi.isUntouched(): Boolean = label.trim().isEmpty() && priceToSubunits(totalText) == 0L

/**
 * Rows with a price but no name, which Back must warn about. A name without a price is a free line (a scanned
 * "No bean sprouts"), which Add expense also saves, so it never holds anyone on the page.
 */
fun incompleteItemCount(items: List<EditBillItemUi>): Int = items.count { it.label.isBlank() && !it.isUntouched() }

/** Items auto-save will write; incomplete rows stay local in the editor. */
fun savableItems(items: List<EditBillItemUi>): List<EditBillItemUi> = items.filter { it.isComplete() }

/**
 * Rows an auto-save writes, as (index in [items], row). An incomplete row that was saved before is
 * written as its last saved version, because omitting it would tombstone the item and its claims
 * while the user is merely retyping its name.
 *
 * A named row with no price counts as unfinished while typing, but once the user is [leaving] it is a free line
 * and is written as it stands.
 */
fun submitRows(
    items: List<EditBillItemUi>,
    lastSaved: Map<String, EditBillItemUi>,
    leaving: Boolean = false,
): List<Pair<Int, EditBillItemUi>> =
    items.mapIndexedNotNull { i, row ->
        when {
            row.isComplete() || (leaving && row.label.isNotBlank()) -> i to row
            row.id != null -> lastSaved[row.id]?.let { i to it }
            else -> null
        }
    }

/** What Back must warn about before leaving, or null when nothing would be lost. */
fun leaveNotice(title: String, items: List<EditBillItemUi>): String? =
    incompleteItemsNotice(incompleteItemCount(items))
        ?: when {
            title.trim().isEmpty() && items.any { !it.isUntouched() } -> "Give the bill a name or it won't be saved."
            // A bill needs at least one priced item, so a named bill with none would leave unsaved.
            title.trim().isNotEmpty() && savableItems(items).isEmpty() && items.any { it.label.isNotBlank() } ->
                "Add a price to at least one item or your changes won't be saved."
            title.trim().isNotEmpty() && savableItems(items).isEmpty() -> "Add at least one item or this bill won't be saved."
            else -> null
        }

/** Auto-save runs only for a named bill with at least one complete item. */
fun canAutoSave(title: String, items: List<EditBillItemUi>): Boolean = title.trim().isNotEmpty() && savableItems(items).isNotEmpty()

/** One-line Back notice for [count] incomplete rows, or null when there is nothing to warn about. */
fun incompleteItemsNotice(count: Int): String? = when {
    count <= 0 -> null
    count == 1 -> "1 item has a price but no name. Name it or remove it."
    else -> "$count items have a price but no name. Name them or remove them."
}

/** How a re-scan lands on a bill that already has items. */
enum class ScanMergeMode { ADD, REPLACE }

/** An extras field whose second-scan value differs from what the bill has; the user confirms each. */
enum class ExtraField { TAX, GRATUITY, OTHER_CHARGES, TIP, DISCOUNT }

data class ExtraSuggestion(val field: ExtraField, val currentText: String, val scannedText: String)

data class ScanMergeResult(
    val state: EditBillState,
    /** Empty for [ScanMergeMode.REPLACE]. For ADD, extras are never summed, only suggested. */
    val suggestions: List<ExtraSuggestion>,
)

/**
 * Applies a completed scan to the editor state. ADD appends the scanned items and keeps the current
 * extras: a second partial photo usually repeats the totals block, so summing would double-count.
 * Differing scanned extras come back as [ExtraSuggestion]s instead. REPLACE is the old behaviour.
 */
fun mergeScan(current: EditBillState, scanned: EditBillState, mode: ScanMergeMode): ScanMergeResult {
    if (mode == ScanMergeMode.REPLACE || current.items.none { it.isComplete() }) {
        return ScanMergeResult(
            state = current.copy(
                items = scanned.items,
                taxText = scanned.taxText,
                gratuityText = scanned.gratuityText,
                otherChargesText = scanned.otherChargesText,
                tipText = scanned.tipText,
                discountText = scanned.discountText,
                verified = scanned.verified,
            ),
            suggestions = emptyList(),
        )
    }
    val kept = current.items.filterNot { it.isUntouched() }
    val pairs = listOf(
        Triple(ExtraField.TAX, current.taxText, scanned.taxText),
        Triple(ExtraField.GRATUITY, current.gratuityText, scanned.gratuityText),
        Triple(ExtraField.OTHER_CHARGES, current.otherChargesText, scanned.otherChargesText),
        Triple(ExtraField.TIP, current.tipText, scanned.tipText),
        Triple(ExtraField.DISCOUNT, current.discountText, scanned.discountText),
    )
    val suggestions = pairs.mapNotNull { (f, cur, sc) ->
        if (priceToSubunits(sc) != 0L && priceToSubunits(sc) != priceToSubunits(cur)) ExtraSuggestion(f, cur, sc) else null
    }
    return ScanMergeResult(
        state = current.copy(items = kept + scanned.items, verified = current.verified && scanned.verified),
        suggestions = suggestions,
    )
}

/** Applies one confirmed suggestion. */
fun EditBillState.withExtra(s: ExtraSuggestion): EditBillState = when (s.field) {
    ExtraField.TAX -> copy(taxText = s.scannedText)
    ExtraField.GRATUITY -> copy(gratuityText = s.scannedText)
    ExtraField.OTHER_CHARGES -> copy(otherChargesText = s.scannedText)
    ExtraField.TIP -> copy(tipText = s.scannedText)
    ExtraField.DISCOUNT -> copy(discountText = s.scannedText)
}
