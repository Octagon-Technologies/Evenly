package app.splitevenly.ui.screen.group

import app.splitevenly.core.id.UserId
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.expense.ExpenseCategory
import app.splitevenly.domain.expense.ExpenseShare
import app.splitevenly.domain.expense.SPLIT_MODE_ITEMIZED
import app.splitevenly.domain.group.Group
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.currencySymbol
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.theme.categoryColor
import kotlinx.datetime.LocalDate

/** Mapped state for the Group home Expenses tab — pure, so it is unit-testable without Compose. */
data class GroupExpensesUi(
    val groupName: String,
    val groupEmoji: String,
    val state: ExpensesState,
    val days: List<ExpenseDayUi>,
)

/**
 * Maps the group + its expenses + members into the Expenses-tab UI. Expenses arrive newest-first
 * (repo contract), and `groupBy` preserves that order, so day sections come out newest-first too.
 * Per-participant "remaining of original" needs the share rows (a follow-up slice); the feed shows
 * the full expense amount for now.
 */
fun buildGroupExpenses(
    group: Group?,
    expenses: List<Expense>,
    members: List<Member>,
    currentUserId: UserId?,
    today: String,
    sharesByExpenseId: Map<String, List<ExpenseShare>> = emptyMap(),
    readiness: ListReadiness = ListReadiness.Ready,
): GroupExpensesUi {
    val name = group?.name ?: ""
    val emoji = group?.emoji ?: "💸"
    val state =
        when {
            group == null -> {
                ExpensesState.Loading
            }

            // Room answers instantly with an empty list before the group's first pull lands, so an empty
            // list only means "no expenses" once hydration says so.
            expenses.isEmpty() -> {
                when (readiness) {
                    ListReadiness.Ready -> ExpensesState.Empty
                    ListReadiness.Waiting -> ExpensesState.Loading
                    is ListReadiness.Failed -> ExpensesState.Failed
                }
            }

            else -> {
                ExpensesState.Populated
            }
        }
    if (state != ExpensesState.Populated) return GroupExpensesUi(name, emoji, state, emptyList())

    val nameByUser = members.associate { it.userId.value to capitalizeName(it.displayName ?: "Someone") }
    val days =
        expenses.groupBy { it.expenseDate }.map { (date, list) ->
            ExpenseDayUi(
                label = dayLabel(date, today),
                items = list.map { it.toItemUi(currentUserId, nameByUser, sharesByExpenseId[it.id.value].orEmpty()) },
            )
        }
    return GroupExpensesUi(name, emoji, ExpensesState.Populated, days)
}

/** The current user's position on one expense: positive = owed to them, negative = they owe. */
private data class PersonalStake(
    val owedToYou: Boolean,
    val subunits: Long,
) {
    val label: String get() = if (owedToYou) "you're owed" else "you owe"
}

/**
 * What this expense means for [me], from the unsettled shares: if I paid, I'm owed whatever the *other*
 * participants still owe; otherwise I owe my own remaining share. Returns null when I'm square on it
 * (settled, payer-only with nothing outstanding, or not a participant).
 */
private fun Expense.personalStake(
    me: UserId?,
    shares: List<ExpenseShare>,
): PersonalStake? {
    if (me == null || shares.isEmpty()) return null
    val iAmPayer = payerUserId != null && payerUserId == me
    return if (iAmPayer) {
        val owed = shares.filter { it.userId != me }.sumOf { it.remainingSubunits.coerceAtLeast(0L) }
        val credit = shares.filter { it.userId != me }.sumOf { -it.remainingSubunits.coerceAtMost(0L) }
        when {
            owed > 0L -> PersonalStake(owedToYou = true, subunits = owed)
            credit > 0L -> PersonalStake(owedToYou = false, subunits = credit)
            else -> null
        }
    } else {
        val mine = shares.filter { it.userId == me }.sumOf { it.remainingSubunits }
        when {
            mine > 0L -> PersonalStake(owedToYou = false, subunits = mine)
            mine < 0L -> PersonalStake(owedToYou = true, subunits = -mine)
            else -> null
        }
    }
}

/**
 * Derived, not stored: settled once everyone other than the payer has paid me back the whole bill.
 * The shares must cover the full amount first, so a split-by-items bill with unclaimed lines stays
 * active even when every claimed share is paid (the payer's own claim alone used to read as settled).
 */
internal fun Expense.isSettled(shares: List<ExpenseShare>): Boolean {
    if (shares.isEmpty()) return false
    if (shares.sumOf { it.owedSubunits } < amountSubunits) return false
    return shares.filter { payerUserId == null || it.userId != payerUserId }.all { it.remainingSubunits == 0L }
}

/** Whether [me] paid for this expense or holds any share of it, settled or not. */
internal fun Expense.isInvolved(
    me: UserId?,
    shares: List<ExpenseShare>,
): Boolean {
    if (me == null) return false
    return payerUserId == me || shares.any { it.userId == me }
}

private fun Expense.toItemUi(
    currentUserId: UserId?,
    nameByUser: Map<String, String>,
    shares: List<ExpenseShare>,
): ExpenseItemUi {
    val payer =
        when {
            payerUserId == null -> "Someone"
            payerUserId == currentUserId -> "You"
            else -> nameByUser[payerUserId.value] ?: "Someone"
        }
    val category = ExpenseCategory.fromId(categoryId) ?: ExpenseCategory.OTHER
    val amount = amountSubunits / 100.0
    val stake = personalStake(currentUserId, shares)
    return ExpenseItemUi(
        id = id.value,
        title = title,
        sub = "$payer paid",
        icon = categoryIcon(category),
        remaining = amount,
        original = amount,
        settled = isSettled(shares),
        currencySymbol = currencySymbol(currency),
        payerName = payer,
        payerIsMe = payerUserId != null && payerUserId == currentUserId,
        amountLabel = moneySubunits(amountSubunits, currency),
        categoryColor = categoryColor(category),
        stakeLabel = stake?.label,
        stakeAmount = stake?.let { moneySubunits(it.subunits, currency) },
        stakeOwedToYou = stake?.owedToYou ?: false,
        involved = isInvolved(currentUserId, shares),
        itemized = splitMode == SPLIT_MODE_ITEMIZED,
    )
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "Today" for the current date, else "Wed, May 22"; falls back to the raw ISO string. */
fun dayLabel(
    date: String,
    today: String,
): String {
    if (date == today) return "Today"
    return runCatching {
        val d = LocalDate.parse(date)
        val dow =
            d.dayOfWeek.name
                .take(3)
                .lowercase()
                .replaceFirstChar { it.uppercase() }
        "$dow, ${MONTHS[d.monthNumber - 1]} ${d.dayOfMonth}"
    }.getOrDefault(date)
}
