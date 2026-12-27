package app.splitevenly.ui.screen.expense

import app.splitevenly.domain.auth.NotificationPrefs
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.platform.NotificationPermissionStatus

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
    // Empty when nobody owes the user yet: a friend paid, or an itemized bill has no picks.
    val debtors: List<HandleAskDebtor> = emptyList(),
) {
    /** Who the "taps Pay and lands here" preview names: someone with the app when there is one. */
    val previewDebtor: HandleAskDebtor? get() = debtors.firstOrNull { it.hasApp } ?: debtors.firstOrNull()
}

/** The ask for an expense just saved. It names who owes the user only when the user paid. */
fun handleAskFor(
    meUserId: String,
    payerUserId: String,
    title: String,
    currency: String,
    shares: List<Pair<String, Long>>,
    nameOf: (userId: String) -> String?,
    hasApp: (userId: String) -> Boolean = { true },
): HandleAskUi {
    val debtors =
        shares
            .takeIf { payerUserId == meUserId }
            .orEmpty()
            .filter { (userId, owed) -> userId != meUserId && owed > 0 }
            .map { (userId, owed) -> HandleAskDebtor(capitalizeName(nameOf(userId) ?: "Someone"), owed, hasApp(userId)) }
    return HandleAskUi(title.trim().ifEmpty { "Expense" }, currency, debtors)
}

/** Whether to show the ask: after every new expense until there is a handle or "Never show again". */
fun shouldShowHandleAsk(
    handles: Map<PaymentApp, String>,
    neverAgain: Boolean,
): Boolean = !neverAgain && handles.values.all { it.isBlank() }

/**
 * Whether to offer notifications after an expense. A refusal the OS already holds can't be asked again, so
 * it stays quiet. The stored [prefs] only count with an OS grant: old rows say "on" without ever having one.
 */
fun shouldAskNotifications(
    answered: Boolean,
    status: NotificationPermissionStatus,
    prefs: NotificationPrefs,
): Boolean =
    !answered &&
        when (status) {
            NotificationPermissionStatus.NotDetermined -> true
            NotificationPermissionStatus.Denied -> false
            NotificationPermissionStatus.Granted, NotificationPermissionStatus.NotApplicable ->
                !prefs.newExpenses && !prefs.payments
        }

/**
 * "Maya, Jo and Sam owe you $32 each" under the sheet's header. Equal shares say "each"; unequal ones
 * say the total, because listing three different amounts in one line is unreadable.
 */
fun handleAskSummary(
    ask: HandleAskUi,
    money: (subunits: Long) -> String,
): String? {
    if (ask.debtors.isEmpty()) return null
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
