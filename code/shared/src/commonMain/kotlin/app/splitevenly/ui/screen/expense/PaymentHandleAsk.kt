package app.splitevenly.ui.screen.expense

import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.settlement.PaymentApp

/** Someone who owes the payer a share of the expense just saved. */
data class HandleAskDebtor(
    val name: String,
    val owedSubunits: Long,
    // Added by name, no app: they never see a Pay button, so the preview shouldn't name them if it can help it.
    val hasApp: Boolean = true,
)

/** What the after-save "let them pay you" sheet needs about the expense just saved. */
data class HandleAskUi(
    val expenseTitle: String,
    val currency: String,
    val debtors: List<HandleAskDebtor>,
) {
    /** Who the "taps Pay and lands here" preview names: someone with the app when there is one. */
    val previewDebtor: HandleAskDebtor get() = debtors.firstOrNull { it.hasApp } ?: debtors.first()
}

/** The sheet stops appearing after this many showings, whatever the answer was. */
const val HANDLE_ASK_MAX_SHOWS = 3

/**
 * The ask for an expense just saved, or null when it does not apply: the user did not pay, or nobody else
 * owes a share (a solo expense has no one to pay the user back).
 */
fun handleAskFor(
    meUserId: String,
    payerUserId: String,
    title: String,
    currency: String,
    shares: List<Pair<String, Long>>,
    nameOf: (userId: String) -> String?,
    hasApp: (userId: String) -> Boolean = { true },
): HandleAskUi? {
    if (payerUserId != meUserId) return null
    val debtors =
        shares
            .filter { (userId, owed) -> userId != meUserId && owed > 0 }
            .map { (userId, owed) -> HandleAskDebtor(capitalizeName(nameOf(userId) ?: "Someone"), owed, hasApp(userId)) }
    if (debtors.isEmpty()) return null
    return HandleAskUi(title.trim().ifEmpty { "Expense" }, currency, debtors)
}

/** Whether to show the ask: only to someone with no handle yet, and only a few times in total. */
fun shouldShowHandleAsk(
    handles: Map<PaymentApp, String>,
    timesShown: Int,
): Boolean = handles.values.all { it.isBlank() } && timesShown < HANDLE_ASK_MAX_SHOWS

/**
 * "Maya, Jo and Sam owe you $32 each" under the sheet's header. Equal shares say "each"; unequal ones
 * say the total, because listing three different amounts in one line is unreadable.
 */
fun handleAskSummary(
    ask: HandleAskUi,
    money: (subunits: Long) -> String,
): String {
    val names = ask.debtors.map { it.name }
    val who =
        when (names.size) {
            1 -> names[0]
            2 -> "${names[0]} and ${names[1]}"
            3 -> "${names[0]}, ${names[1]} and ${names[2]}"
            else -> "${names[0]}, ${names[1]} and ${names.size - 2} others"
        }
    if (names.size == 1) return "$who owes you ${money(ask.debtors[0].owedSubunits)}"
    val amounts = ask.debtors.map { it.owedSubunits }.distinct()
    return if (amounts.size == 1) {
        "$who owe you ${money(amounts[0])} each"
    } else {
        "$who owe you ${money(ask.debtors.sumOf { it.owedSubunits })}"
    }
}
