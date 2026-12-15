package app.splitevenly.ui.screen.group

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Debt
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.group.Group
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.people.capitalizeName

/**
 * Aggregates for the Overview tab — pure, so it is unit-testable without Compose. All money is in
 * subunits; the screen formats with [app.splitevenly.ui.components.moneySubunits].
 */
data class OverviewDebt(val debtor: String, val creditor: String, val amount: Long, val currency: String)

data class GroupOverviewUi(
    val groupName: String,
    val groupEmoji: String,
    val byDay: List<Pair<String, Long>>,
    val byMember: List<Pair<String, Long>>,
    val totalSubunits: Long,
    val expenseCount: Int,
    val perPersonSubunits: Long,
    val currencyCode: String,
    val balances: List<OverviewDebt>,
)

/**
 * Folds the group + its expenses + members + balances into the Overview aggregates.
 *
 * `byDay` groups expenses by [Expense.expenseDate] (sum of amounts), labeled via [dayLabel] (reused
 * from the Expenses tab). `byMember` groups by payer, summing amounts, naming via [members] — a null
 * payer rolls up under "Outside". `perPerson` divides the total across the member count
 * (guarded against an empty roster). Balances resolve debtor/creditor names from [members],
 * falling back to "Someone"; the current user is NOT specialized to "You" here.
 */
fun buildOverview(
    group: Group?,
    expenses: List<Expense>,
    members: List<Member>,
    balances: List<Debt>,
    today: String,
    selectedCurrency: String? = null,
): GroupOverviewUi {
    val name = group?.name ?: ""
    val emoji = group?.emoji ?: "💸"
    val currency = selectedCurrency ?: group?.baseCurrency?.takeIf { code -> expenses.any { it.currency == code } }
        ?: expenses.firstOrNull()?.currency ?: group?.baseCurrency ?: "USD"
    val filtered = expenses.filter { it.currency == currency }
    val nameByUser = members.associate { it.userId.value to capitalizeName(it.displayName ?: "Someone") }

    val byDay =
        filtered
            .groupBy { it.expenseDate }
            .map { (date, list) -> dayLabel(date, today) to list.sumOf { it.amountSubunits } }

    val byMember =
        filtered
            .groupBy { it.payerUserId }
            .map { (payer, list) ->
                val label = payerName(payer, nameByUser)
                label to list.sumOf { it.amountSubunits }
            }

    val total = filtered.sumOf { it.amountSubunits }
    val count = filtered.size
    val perPerson = total / maxOf(1, members.size)

    val balanceRows =
        balances.map { d ->
            OverviewDebt(memberName(d.debtorUserId, nameByUser), memberName(d.creditorUserId, nameByUser), d.amountSubunits, d.currency)
        }

    return GroupOverviewUi(
        groupName = name,
        groupEmoji = emoji,
        byDay = byDay,
        byMember = byMember,
        totalSubunits = total,
        expenseCount = count,
        perPersonSubunits = perPerson,
        currencyCode = currency,
        balances = balanceRows,
    )
}

private fun payerName(
    payer: UserId?,
    nameByUser: Map<String, String>,
): String = if (payer == null) "Outside" else nameByUser[payer.value] ?: "Outside"

private fun memberName(
    userId: UserId,
    nameByUser: Map<String, String>,
): String = nameByUser[userId.value] ?: "Someone"
