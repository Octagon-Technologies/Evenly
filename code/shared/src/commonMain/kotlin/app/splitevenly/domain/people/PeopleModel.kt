package app.splitevenly.domain.people

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Debt
import app.splitevenly.domain.balance.netByPair

/**
 * The People tab's model: who owes the viewer, across every group, with names the viewer has linked
 * treated as one person (`docs/features/people-tab.md`).
 *
 * Pure. The repository feeds it rows; nothing here knows about Room.
 */

/** One share line involving the viewer. [remainingSubunits] can be 0 (paid back) but is never negative here. */
data class PeopleLine(
    val groupId: String,
    val groupName: String,
    val groupEmoji: String,
    val isQuick: Boolean,
    val expenseId: String,
    val title: String,
    /** ISO calendar day, "2026-11-20". Sorts correctly as text. */
    val expenseDate: String,
    val currency: String,
    val debtorUserId: String,
    val creditorUserId: String,
    val remainingSubunits: Long,
    /** The share before any payment: what a paid-back line shows, since its remaining is 0. */
    val owedSubunits: Long = remainingSubunits,
    /** Extra money nobody has used yet, owed back by [debtorUserId], rather than a share of an expense. */
    val isExtra: Boolean = false,
    /** The part of the share that extra money paid. */
    val coveredSubunits: Long = 0L,
)

/** One live payment the viewer made or received. */
data class PeoplePayment(
    val groupId: String,
    val fromUserId: String,
    val toUserId: String,
    val currency: String,
    val amountSubunits: Long,
    /** Epoch millis. */
    val settledAt: Long,
    /** [settledAt] as the viewer's calendar day, ISO. */
    val day: String,
    /** Shared by the rows of one netted payment. */
    val linkId: String? = null,
)

/** One ACTIVE member of one of the viewer's groups. */
data class RosterEntry(
    val groupId: String,
    val groupName: String,
    val groupEmoji: String,
    val userId: String,
    val displayName: String?,
    val isPlaceholder: Boolean,
)

enum class LinkKind { SAME, NOT_SAME }

data class NameLink(
    val id: String,
    val userId: String,
    val personId: String,
    val kind: LinkKind,
)

/**
 * One direction between the viewer and a person in one group, in one currency, before netting. In
 * [Person.groups] it is what they owe the viewer; in [Person.youOweGroups], what the viewer owes them.
 */
data class PersonGroup(
    val groupId: String,
    /** Which of the person's names this group knows them by: the debtor on a payment recorded here. */
    val memberUserId: String,
    val groupName: String,
    val groupEmoji: String,
    val isQuick: Boolean,
    val currency: String,
    val amountSubunits: Long,
    /** The person's name in this group when it differs from [Person.name] ("Pookie"); null otherwise. */
    val alias: String?,
    /** Date of the oldest unpaid expense behind [amountSubunits]. Drives "oldest first". */
    val oldestDate: String,
)

/** One expense behind a person's total. */
data class PersonExpense(
    val expenseId: String,
    val groupId: String,
    val groupName: String,
    val isQuick: Boolean,
    val title: String,
    val expenseDate: String,
    val currency: String,
    val amountSubunits: Long,
    val alias: String?,
    /** The viewer owes (or owed) this one; false when they owe the viewer. */
    val youOwe: Boolean = false,
    /** Fully paid back. [amountSubunits] is then what was owed. */
    val paid: Boolean = false,
    /** Extra money to pay back, not an expense: there is no bill to open. */
    val isExtra: Boolean = false,
    /** How much of it extra money paid. */
    val coveredSubunits: Long = 0L,
    /** The whole share before anything was paid back; [amountSubunits] is what is left of it while open. */
    val owedSubunits: Long = amountSubunits,
) {
    /** Paid back so far, by payments or extra money. */
    val paidBackSubunits: Long get() = if (paid) owedSubunits else (owedSubunits - amountSubunits).coerceAtLeast(0L)
}

/** Where money paid ahead goes: the group the two last shared an expense in. */
data class ExtraHome(
    val groupId: String,
    val memberUserId: String,
    val currency: String,
)

/** Extra money between the viewer and a person in one currency, while some of it is still unused. */
data class PersonExtra(
    val currency: String,
    /** The viewer paid it. */
    val fromViewer: Boolean,
    val leftSubunits: Long,
    /** Open and paid expenses it went to, newest first. */
    val usedOn: List<PersonExpense>,
) {
    val paidSubunits: Long get() = leftSubunits + usedOn.sumOf { it.coveredSubunits }
}

/** A name in one group, for the "Same name elsewhere" card and a person's linked names. */
data class LinkCandidate(
    val userId: String,
    val name: String,
    val groupId: String,
    val groupName: String,
    val groupEmoji: String,
    /** What this name owes the viewer on balance, per currency. */
    val owedByCurrency: Map<String, Long>,
)

/** One group's share of a person's netted amount. [owesYou] false: there, the viewer owes them. */
data class GroupNet(
    val group: PersonGroup,
    val owesYou: Boolean,
    val amountSubunits: Long,
)

data class Person(
    /** Stable id for navigation: the account id when there is one, otherwise the anchor name's id. */
    val key: String,
    val name: String,
    val hasAccount: Boolean,
    /** Every user id that is this person in the viewer's groups. */
    val memberIds: Set<String>,
    /** Every group any of [memberIds] is in, owing or not. */
    val groupIds: Set<String>,
    /** Linked names other than the one shown, with where each lives. */
    val otherNames: List<LinkCandidate>,
    val groups: List<PersonGroup>,
    val expenses: List<PersonExpense>,
    /** Exact same-name matches waiting for a Link or No. */
    val sameNameMatches: List<LinkCandidate>,
    /** What the viewer owes them, per group and currency, before netting. */
    val youOweGroups: List<PersonGroup> = emptyList(),
    /** The expenses behind [youOweGroups]. */
    val youOweExpenses: List<PersonExpense> = emptyList(),
    /** Expenses between the two that are fully paid back, either way, newest first. */
    val paidExpenses: List<PersonExpense> = emptyList(),
    /** The newest payment between the two in scope. */
    val lastPayment: PeoplePayment? = null,
    /** Null when the two have never shared an expense in scope, so there is nowhere to record paying ahead. */
    val extraHome: ExtraHome? = null,
    /** Which of [memberIds] has signed up, if any. */
    val accountId: String? = null,
    /** Each of [memberIds] in each group it is in. */
    val memberships: List<Membership> = emptyList(),
) {
    val extras: List<PersonExtra> =
        (expenses + youOweExpenses).filter { it.isExtra }.groupBy { it.currency to !it.youOwe }.map { (key, left) ->
            val (currency, fromViewer) = key
            // Whoever paid ahead is the one whose own shares it covers.
            val used =
                (expenses + youOweExpenses + paidExpenses).filter {
                    it.coveredSubunits > 0 && it.currency == currency &&
                        it.youOwe == fromViewer
                }
            PersonExtra(currency, fromViewer, left.sumOf { it.amountSubunits }, used.sortedByDescending { it.expenseDate })
        }

    /** Open expenses both ways that cancel to nothing: even, but not paid. */
    val isEven: Boolean get() = !owesYou && !youOweThem && (expenses.isNotEmpty() || youOweExpenses.isNotEmpty())

    /** Everything they owe the viewer per currency, before netting. Never summed across currencies. */
    val totals: Map<String, Long> =
        groups.groupBy { it.currency }.mapValues { (_, g) -> g.sumOf { it.amountSubunits } }

    /** Everything the viewer owes them per currency, before netting. */
    val youOweTotals: Map<String, Long> =
        youOweGroups.groupBy { it.currency }.mapValues { (_, g) -> g.sumOf { it.amountSubunits } }

    private val net: List<Debt> =
        netByPair(
            totals.map { (currency, amount) -> Debt(THEM, VIEWER, currency, amount) } +
                youOweTotals.map { (currency, amount) -> Debt(VIEWER, THEM, currency, amount) },
        )

    /** What they owe the viewer on balance, per currency: the figure to show and to settle (D-02). */
    val netTotals: Map<String, Long> = net.filter { it.debtorUserId == THEM }.associate { it.currency to it.amountSubunits }

    /** What the viewer owes them on balance, per currency. A currency is in this or [netTotals], never both. */
    val netYouOweTotals: Map<String, Long> = net.filter { it.debtorUserId == VIEWER }.associate { it.currency to it.amountSubunits }

    /**
     * What each group adds to the netted amount, largest first. A group that comes out even is left out.
     * Within a currency these add up, signed, to [netTotals] or [netYouOweTotals].
     */
    val netGroups: List<GroupNet> =
        (groups + youOweGroups)
            .distinctBy { it.groupId to it.currency }
            .mapNotNull { g ->
                fun inGroup(
                    side: List<PersonGroup>,
                    debtor: UserId,
                    creditor: UserId,
                ) = side
                    .filter { it.groupId == g.groupId && it.currency == g.currency }
                    .map { Debt(debtor, creditor, it.currency, it.amountSubunits) }
                val debt = netByPair(inGroup(groups, THEM, VIEWER) + inGroup(youOweGroups, VIEWER, THEM)).singleOrNull()
                debt?.let { GroupNet(g, owesYou = it.debtorUserId == THEM, amountSubunits = it.amountSubunits) }
            }.sortedWith(compareByDescending<GroupNet> { it.amountSubunits }.thenBy { it.group.groupName })

    val owesYou: Boolean get() = netTotals.isNotEmpty()

    val youOweThem: Boolean get() = netYouOweTotals.isNotEmpty()

    private companion object {
        // Stand-ins so a person's linked names net as one side of one pair.
        val THEM = UserId("them")
        val VIEWER = UserId("viewer")
    }
}

/**
 * The People tab for one [scope], each person at the difference between the two directions (D-02). Someone
 * is in both [owing] and [youOwe] only when they owe in one currency and are owed in another.
 */
data class PeopleSummary(
    /** People who owe the viewer on balance in [scope]. */
    val owing: List<Person>,
    /** People with history in [scope] and nothing owed on balance, newest activity first. */
    val settled: List<Person>,
    /** Everyone in the viewer's groups, owing or not: the "People you know" source when adding someone. */
    val everyone: List<Person> = owing + settled,
    /** People the viewer owes on balance in [scope]. */
    val youOwe: List<Person> = emptyList(),
    val scope: PeopleScope = PeopleScope.All,
    /** The tail of [settled] quiet for over [RECENTLY_SETTLED_DAYS]: folded away on screen (N6). */
    val settledEarlier: List<Person> = emptyList(),
) {
    /** [settled] without [settledEarlier]. */
    val settledRecently: List<Person> = settled.dropLast(settledEarlier.size)

    /** The netted [owing] rows added up, per currency. */
    val totals: Map<String, Long> = sumByCurrency(owing.map { it.netTotals })

    /** The netted [youOwe] rows added up, per currency. */
    val youOweTotals: Map<String, Long> = sumByCurrency(youOwe.map { it.netYouOweTotals })
}

private fun sumByCurrency(totals: List<Map<String, Long>>): Map<String, Long> =
    totals.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, amounts) -> amounts.sum() }
