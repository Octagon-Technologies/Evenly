package app.splitevenly.ui.screen.bill

/** A full read still running behind a first draft that is already on screen. [final] is null once [done] if it failed. */
data class ItemCheck(
    val readId: Long,
    val first: EditBillState,
    val done: Boolean = false,
    val final: EditBillState? = null,
)

/** [corrected] names what the full read changed, for the notice above the items. */
internal class CheckedScan(val state: EditBillState, val corrected: List<String>)

private data class LineMoney(val quantity: Int, val total: Long)

private fun EditBillItemUi.money() = LineMoney(quantity, priceToSubunits(totalText))

/** Free lines are left out: one read listing "No onions" and the other not changes what nobody owes. */
private fun List<EditBillItemUi>.charged() = filter { it.money().total != 0L }

private fun EditBillItemUi.name() = label.trim().lowercase()

private fun EditBillItemUi.reads(other: EditBillItemUi) = name() == other.name() && money() == other.money()

/**
 * Applies the full read ([final]) over a first draft ([first]) that the person may have edited since ([current]).
 * What they left alone takes the full read's value, and what they changed stays theirs.
 *
 * The result is unverified when a correction has nowhere to go because they edited that line, when the full read
 * never came, or when it did not add up. In the last case a first draft that did add up is kept.
 */
internal fun settleScan(first: EditBillState, current: EditBillState, final: EditBillState?): CheckedScan {
    if (final == null || (first.verified && !final.verified)) return CheckedScan(current.copy(verified = false), emptyList())

    val corrected = mutableListOf<String>()
    var unplaced = false

    fun extra(name: String, field: EditBillState.() -> String): String {
        val was = priceToSubunits(first.field())
        val now = priceToSubunits(final.field())
        val shown = priceToSubunits(current.field())
        return when {
            now == was || shown == now -> current.field()
            shown == was -> final.field().also { corrected += name }
            else -> current.field().also { unplaced = true }
        }
    }

    // Counted rather than compared in order: the same lines read in another order charge the same.
    val firstMoney = first.items.charged().map { it.money() }.toMutableList()
    val changed = final.items.charged().filterNot { firstMoney.remove(it.money()) }
    val sameMoney = changed.isEmpty() && firstMoney.isEmpty()
    val untouched = current.items.size == first.items.size && current.items.zip(first.items).all { (a, b) -> a.reads(b) }
    val aligned = first.items.size == final.items.size &&
        first.items.zip(final.items).all { (a, b) -> a.name() == b.name() || a.money() == b.money() }

    val items = when {
        untouched -> {
            if (!sameMoney) corrected += changed.map { it.label.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("the items") }
            final.items
        }
        sameMoney -> current.items
        aligned -> {
            // A line has no id of its own, so an unedited one is found by what it says.
            val left = first.items.indices.toMutableList()
            val settled = current.items.map { line ->
                val at = left.firstOrNull { first.items[it].reads(line) } ?: return@map line
                left -= at
                if (first.items[at].money() != final.items[at].money()) corrected += final.items[at].label.trim().ifEmpty { "an item" }
                final.items[at]
            }
            unplaced = left.any { at ->
                val now = final.items[at].money()
                first.items[at].money() != now && settled.none { it.name() == final.items[at].name() && it.money() == now }
            }
            settled
        }
        else -> current.items.also { unplaced = true }
    }
    val state = current.copy(
        items = items,
        taxText = extra("the tax") { taxText },
        gratuityText = extra("the gratuity") { gratuityText },
        otherChargesText = extra("other charges") { otherChargesText },
        tipText = extra("the tip") { tipText },
        discountText = extra("the discount") { discountText },
    )
    return CheckedScan(state.copy(verified = final.verified && !unplaced), corrected)
}

/** "Loaded Fries, the tax and 2 more", short enough for the notice. */
internal fun correctedNames(names: List<String>): String =
    when {
        names.size <= 1 -> names.firstOrNull().orEmpty()
        names.size <= 3 -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        else -> names.take(2).joinToString(", ") + " and ${names.size - 2} more"
    }
