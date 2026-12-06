package app.splitevenly.domain.group

import app.splitevenly.domain.people.LinkKind
import app.splitevenly.domain.people.NameLink
import app.splitevenly.domain.people.normalizeName

/*
 * Making a group from one-time bills (docs/features/make-group-from-bills.md, §2.5 and §2.8).
 *
 * Who counts as "the same person" across bills. Hand-typed names are group-scoped rows, so the same friend
 * typed on two bills is two user ids. They count as one person only through the viewer's own SAME links,
 * which the people step writes when the viewer picks an earlier name (§2.8). Equal names alone never join
 * two people: every name the viewer types carries a decision, so an undecided pair was typed by someone
 * else and may well be two people.
 */

/** One person on one bill. A placeholder's id is unique to its group; an account's id is shared. */
data class BillPerson(
    val userId: String,
    val name: String,
    val isPlaceholder: Boolean,
    /** When the name was typed. The oldest placeholder survives a fold. */
    val createdAt: Long,
)

/** A bill with its people, as the matcher and the name suggestions see it. [people] may include the viewer. */
data class BillPeople(
    val groupId: String,
    val expenseId: String,
    val title: String,
    /** ISO date, as `expenses.expense_date`. */
    val date: String,
    val createdAt: Long,
    val people: List<BillPerson>,
    /** On a one-time bill's hidden group; only those can be made into a group. */
    val isOneTime: Boolean = false,
    val amountSubunits: Long = 0,
    val currency: String = "USD",
    val groupName: String = "",
    val groupEmoji: String = "",
)

/**
 * Identity key per user id, for every person on [bills]. An account is `u:<id>`; a placeholder linked by the
 * viewer to an account takes that account's key; any other placeholder takes `p:<id>` of the oldest
 * placeholder in its cluster.
 *
 * [links] must be the viewer's own links only. A SAME link is ignored when it would join two accounts,
 * put two people of one bill's group together, or join a pair the viewer marked NOT_SAME.
 */
fun personKeys(
    bills: List<BillPeople>,
    links: List<NameLink>,
): Map<String, String> {
    val person = mutableMapOf<String, BillPerson>()
    val groupsOf = mutableMapOf<String, MutableSet<String>>()
    for (b in bills) {
        for (p in b.people) {
            person.getOrPut(p.userId) { p }
            groupsOf.getOrPut(p.userId) { mutableSetOf() } += b.groupId
        }
    }
    val parent = mutableMapOf<String, String>()

    fun find(x: String): String {
        var r = x
        while (true) {
            val p = parent[r] ?: return r
            if (p == r) return r
            r = p
        }
    }
    val members = person.keys.associateWith { mutableSetOf(it) }.toMutableMap()
    val notSame =
        links
            .filter { it.kind == LinkKind.NOT_SAME }
            .flatMap { listOf(it.userId to it.personId, it.personId to it.userId) }
            .toSet()
    val isAccount = { id: String -> person[id]?.isPlaceholder == false }
    for (link in links.filter { it.kind == LinkKind.SAME }.sortedBy { it.id }) {
        if (link.userId !in person || link.personId !in person) continue
        val ra = find(link.personId)
        val rb = find(link.userId)
        if (ra == rb) continue
        val a = members.getValue(ra)
        val b = members.getValue(rb)
        if (a.any(isAccount) && b.any(isAccount)) continue
        val groupsA = a.flatMap { groupsOf[it].orEmpty() }.toSet()
        if (b.any { id -> groupsOf[id].orEmpty().any { it in groupsA } }) continue
        if (a.any { x -> b.any { y -> (x to y) in notSame } }) continue
        parent[rb] = ra
        a += b
        members.remove(rb)
    }
    val keys = mutableMapOf<String, String>()
    for ((root, ids) in members) {
        if (find(root) != root) continue
        val account = ids.firstOrNull(isAccount)
        val key =
            if (account != null) {
                "u:$account"
            } else {
                "p:" + ids.map { person.getValue(it) }.minWith(compareBy<BillPerson>({ it.createdAt }, { it.userId })).userId
            }
        ids.forEach { keys[it] = key }
    }
    return keys
}

/** The other people on [bill] as identity keys, never including [me]. */
fun peopleOf(
    bill: BillPeople,
    me: String,
    keys: Map<String, String>,
): Set<String> =
    bill.people
        .filter { it.userId != me }
        .mapNotNull { keys[it.userId] }
        .toSet()

enum class Overlap { SAME, SOME, NONE }

/** SAME needs both sets equal and non-empty; SOME is any shared person short of that. */
fun overlap(
    a: Set<String>,
    b: Set<String>,
): Overlap =
    when {
        a.isNotEmpty() && a == b -> Overlap.SAME
        a.any { it in b } -> Overlap.SOME
        else -> Overlap.NONE
    }

/** The pick-the-bills screen's three sections (3.5), each newest first. The anchor is in none of them. */
data class BillSections(
    val same: List<BillPeople>,
    val some: List<BillPeople>,
    val other: List<BillPeople>,
)

fun sectionBills(
    anchor: BillPeople,
    others: List<BillPeople>,
    me: String,
    keys: Map<String, String>,
): BillSections {
    val mine = peopleOf(anchor, me, keys)
    val rest = others.filter { it.expenseId != anchor.expenseId }.sortedByDescending { it.createdAt }
    val by = rest.groupBy { overlap(mine, peopleOf(it, me, keys)) }
    return BillSections(
        same = by[Overlap.SAME].orEmpty(),
        some = by[Overlap.SOME].orEmpty(),
        other = by[Overlap.NONE].orEmpty(),
    )
}

/** Stable key for a set of people, for "Not now": independent of bill and set order. */
fun suggestionKey(people: Set<String>): String = people.sorted().joinToString("|")

enum class DismissKind { NOT_NOW, NEVER }

data class SuggestionDismissal(
    val peopleKey: String,
    val kind: DismissKind,
    /** The matching bills at the time of dismissal. */
    val seenExpenseIds: Set<String>,
)

/**
 * NEVER hides for good. NOT_NOW hides until a bill appears that was not there when it was dismissed: ids,
 * not a count, so deleting one bill and adding another still counts as new.
 */
fun isDismissed(
    peopleKey: String,
    billIds: Set<String>,
    dismissals: List<SuggestionDismissal>,
): Boolean {
    val d = dismissals.firstOrNull { it.peopleKey == peopleKey } ?: return false
    return when (d.kind) {
        DismissKind.NEVER -> true
        DismissKind.NOT_NOW -> d.seenExpenseIds.containsAll(billIds)
    }
}

data class GroupSuggestion(
    val people: Set<String>,
    val key: String,
    /** Newest first; always two or more. */
    val bills: List<BillPeople>,
)

/**
 * The Home card's candidates (3.1): sets of people shared exactly by two or more of [bills], minus
 * dismissed sets, most bills first, then the newest bill. [bills] must already be the live, unmerged
 * one-time bills the viewer is on; settled ones count.
 */
fun groupSuggestions(
    bills: List<BillPeople>,
    me: String,
    keys: Map<String, String>,
    dismissals: List<SuggestionDismissal>,
): List<GroupSuggestion> =
    bills
        .groupBy { peopleOf(it, me, keys) }
        .filterKeys { it.isNotEmpty() }
        .filterValues { it.size >= 2 }
        .map { (people, group) ->
            GroupSuggestion(people, suggestionKey(people), group.sortedByDescending { it.createdAt })
        }.filterNot { s -> isDismissed(s.key, s.bills.map { it.expenseId }.toSet(), dismissals) }
        .sortedWith(compareByDescending<GroupSuggestion> { it.bills.size }.thenByDescending { it.bills.first().createdAt })

data class Fold(
    val fromUserId: String,
    val toUserId: String,
)

/**
 * Which placeholders become one in the new group: within each identity, every placeholder folds into the
 * oldest. A placeholder never folds into an account; claiming is the account holder's job.
 */
fun identityPlan(
    selected: List<BillPeople>,
    me: String,
    keys: Map<String, String>,
): List<Fold> {
    val placeholders =
        selected
            .flatMap { b -> b.people.filter { it.isPlaceholder && it.userId != me }.map { b.groupId to it } }
    val folds = mutableListOf<Fold>()
    for ((_, entries) in placeholders.groupBy { keys[it.second.userId] ?: it.second.userId }) {
        val distinct = entries.distinctBy { it.second.userId }
        if (distinct.size < 2) continue
        require(distinct.map { it.first }.toSet().size == distinct.size) {
            "Two placeholders of one identity in the same group would collide on one share"
        }
        val survivor = distinct.map { it.second }.minWith(compareBy<BillPerson>({ it.createdAt }, { it.userId }))
        distinct.map { it.second }.filter { it.userId != survivor.userId }.forEach {
            folds += Fold(it.userId, survivor.userId)
        }
    }
    return folds.sortedBy { it.fromUserId }
}

/** One payment's reach in the group: which expense each of its allocations landed on. */
data class AllocationRef(
    val settlementId: String,
    val expenseId: String,
)

/**
 * "Back to one-time bills" (§2.7) stays only while the group has been used as nothing but those bills: no
 * expense besides the moved ones has ever been added, and no payment ever covered two of them. Callers pass
 * deleted expenses and voided payments too, because the option never comes back once it has gone.
 */
fun canSplitBack(
    movedBillIds: Set<String>,
    groupExpenseIds: Set<String>,
    allocations: List<AllocationRef>,
): Boolean {
    if (groupExpenseIds.any { it !in movedBillIds }) return false
    return allocations.groupBy { it.settlementId }.values.none { refs -> refs.map { it.expenseId }.toSet().size > 1 }
}

/** A person offered while a name is typed (§2.8), with the last bill the viewer split with them. */
data class NameSuggestion(
    val key: String,
    /** The placeholder a new name links to with SAME. */
    val userId: String,
    val name: String,
    val billTitle: String,
    val billDate: String,
    /** Everywhere this person is: ordinary groups newest first, then one-time bills newest first. */
    val places: List<SuggestionPlace> = emptyList(),
)

/** A group, or a one-time bill, which has no group of its own to name. */
data class SuggestionPlace(
    val name: String,
    val emoji: String,
    /** ISO date; set only for a one-time bill, whose title alone is easy to mix up. */
    val billDate: String? = null,
)

/**
 * People to offer for [typed]: hand-typed names whose normalized form starts with it, newest bill first, at
 * most [limit]. Accounts are not offered in v1.
 *
 * One row per name as its letters read, so "Purity" and "purity" are never offered as two people (owner
 * call 2026-12-01); the row is whoever of them is on the newest bill. Its places lead with ordinary groups
 * rather than bills, because the group is what the viewer remembers them by.
 */
fun nameSuggestions(
    typed: String,
    me: String,
    bills: List<BillPeople>,
    keys: Map<String, String>,
    limit: Int = 3,
): List<NameSuggestion> {
    val prefix = normalizeName(typed)
    if (prefix.isEmpty()) return emptyList()
    // normalized name -> (newest bill, the person on it, their identity key)
    val newest = mutableMapOf<String, Triple<BillPeople, BillPerson, String>>()
    // identity key -> group id -> place, newest first (bills are walked newest first)
    val groupsOf = mutableMapOf<String, LinkedHashMap<String, SuggestionPlace>>()
    val oneTimeOf = mutableMapOf<String, LinkedHashMap<String, SuggestionPlace>>()
    for (b in bills.sortedByDescending { it.createdAt }) {
        for (p in b.people) {
            if (!p.isPlaceholder || p.userId == me) continue
            val key = keys[p.userId] ?: "p:${p.userId}"
            if (key.startsWith("u:")) continue
            // Before the name check: a group where they go by another name ("Pookie") is still one of theirs.
            if (b.isOneTime) {
                oneTimeOf.getOrPut(key) { LinkedHashMap() }.getOrPut(b.groupId) { SuggestionPlace(b.title, b.groupEmoji, b.date) }
            } else if (b.groupName.isNotBlank()) {
                groupsOf.getOrPut(key) { LinkedHashMap() }.getOrPut(b.groupId) { SuggestionPlace(b.groupName, b.groupEmoji) }
            }
            val name = normalizeName(p.name)
            if (!name.startsWith(prefix)) continue
            newest.getOrPut(name) { Triple(b, p, key) }
        }
    }
    return newest.values
        .sortedByDescending { it.first.createdAt }
        .take(limit)
        .map { (b, p, key) ->
            val places = groupsOf[key]?.values.orEmpty() + oneTimeOf[key]?.values.orEmpty()
            NameSuggestion(key, p.userId, p.name, b.title, b.date, places)
        }
}

/** "Add new person named Sam": the shown people with exactly that name, each of whom gets a NOT_SAME link. */
fun newPersonNotSameTargets(
    typed: String,
    shown: List<NameSuggestion>,
): List<String> {
    val name = normalizeName(typed)
    return shown.filter { normalizeName(it.name) == name }.map { it.userId }
}
