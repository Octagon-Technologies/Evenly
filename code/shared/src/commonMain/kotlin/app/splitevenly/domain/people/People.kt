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
)

/** A name in one group, for the "Same name elsewhere" card and the Link other names pool. */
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
) {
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
    /** People with history in [scope] who come out even, open expenses on both sides or none. */
    val settled: List<Person>,
    /** Everyone in the viewer's groups, owing or not: the "People you know" source when adding someone. */
    val everyone: List<Person> = owing + settled,
    /** People the viewer owes on balance in [scope]. */
    val youOwe: List<Person> = emptyList(),
    val scope: PeopleScope = PeopleScope.All,
) {
    /** The netted [owing] rows added up, per currency. */
    val totals: Map<String, Long> = sumByCurrency(owing.map { it.netTotals })

    /** The netted [youOwe] rows added up, per currency. */
    val youOweTotals: Map<String, Long> = sumByCurrency(youOwe.map { it.netYouOweTotals })
}

private fun sumByCurrency(totals: List<Map<String, Long>>): Map<String, Long> =
    totals.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, amounts) -> amounts.sum() }

/** Case and spacing never make two names different. */
fun normalizeName(name: String): String =
    name
        .trim()
        .lowercase()
        .split(Regex("\\s+"))
        .joinToString(" ")

/**
 * The existing name that [candidate] would duplicate, or null. "Cynthia", "cynthia" and "cyNthia " are one
 * name: two people in one group can't share a name, or every list and balance would show two of them.
 */
fun duplicateNameOf(
    candidate: String,
    existing: Iterable<String>,
): String? {
    val key = normalizeName(candidate)
    if (key.isEmpty()) return null
    return existing.firstOrNull { normalizeName(it) == key }
}

/** The message shown when a typed name is already taken in the group. */
fun duplicateNameMessage(existing: String): String =
    "${capitalizeName(existing.trim())} is already in this group. Two people can't have the same name, so add a last name or initial."

/**
 * A person's name as shown: each word starts with a capital ("purity wanjiru" becomes "Purity Wanjiru"). Only
 * the first letter changes, so "McDonald" and "DeShawn" keep their inner capitals. Display only: the name is
 * stored as typed.
 */
fun capitalizeName(name: String): String =
    name.split(' ').joinToString(" ") { w -> w.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() } }

private class UnionFind {
    private val parent = mutableMapOf<String, String>()

    fun find(x: String): String {
        var r = x
        while (true) {
            val p = parent[r] ?: return r
            if (p == r) return r
            r = p
        }
    }

    fun union(
        a: String,
        b: String,
    ) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[rb] = ra
    }
}

/**
 * Builds the People tab. [me] is the viewer.
 *
 * [scope] narrows every amount, list and total to one group or to one-time splits, and so decides what
 * nets: across every group on All, only that group's balances when filtered. Who is the same person is
 * still decided over every group, so a filtered view never splits someone the All view keeps whole.
 *
 * [claimedBy] maps a typed-in name to the account that claimed it. A claim moves the name's history to the
 * claimer but leaves the viewer's links pointing at the old placeholder id, so every link is read through
 * this map first; otherwise claiming one linked name splits the person in two.
 */
fun buildPeople(
    me: String,
    lines: List<PeopleLine>,
    roster: List<RosterEntry>,
    links: List<NameLink>,
    claimedBy: Map<String, String> = emptyMap(),
    scope: PeopleScope = PeopleScope.All,
): PeopleSummary {
    val moneyLines = lines.filter(scope::includes)
    val resolved = links.map { it.copy(userId = claimedBy[it.userId] ?: it.userId, personId = claimedBy[it.personId] ?: it.personId) }
    val nameOf = mutableMapOf<String, String>()
    val placeholder = mutableMapOf<String, Boolean>()
    val groupsOf = mutableMapOf<String, MutableSet<String>>()
    val groupMeta = mutableMapOf<String, Triple<String, String, Boolean>>()
    for (r in roster) {
        if (r.userId == me) continue
        r.displayName?.let { nameOf[r.userId] = it }
        placeholder[r.userId] = r.isPlaceholder
        groupsOf.getOrPut(r.userId) { mutableSetOf() } += r.groupId
        groupMeta.getOrPut(r.groupId) { Triple(r.groupName, r.groupEmoji, false) }
    }
    for (l in lines) {
        groupMeta[l.groupId] = Triple(l.groupName, l.groupEmoji, l.isQuick)
        for (id in listOf(l.debtorUserId, l.creditorUserId)) {
            if (id != me) groupsOf.getOrPut(id) { mutableSetOf() } += l.groupId
        }
    }
    val everyone = groupsOf.keys
    val hasAccount = { id: String -> placeholder[id] == false }

    val uf = UnionFind()
    val members = mutableMapOf<String, MutableSet<String>>().apply { everyone.forEach { put(it, mutableSetOf(it)) } }
    val sameLinks = resolved.filter { it.kind == LinkKind.SAME && it.userId in everyone && it.personId in everyone }
    for (link in sameLinks.sortedBy { it.id }) {
        val ra = uf.find(link.personId)
        val rb = uf.find(link.userId)
        if (ra == rb) continue
        val a = members.getValue(ra)
        val b = members.getValue(rb)
        // Two accounts are two people, and nobody is in one group twice. A link that breaks either rule
        // (two names later claimed by different accounts, someone added to a group later) is ignored rather
        // than trusted.
        if (a.any(hasAccount) && b.any(hasAccount)) continue
        if (sharesGroup(a, b, groupsOf)) continue
        uf.union(ra, rb)
        val root = uf.find(ra)
        val merged = (a + b).toMutableSet()
        members.remove(ra)
        members.remove(rb)
        members[root] = merged
    }
    val notSame =
        resolved
            .filter { it.kind == LinkKind.NOT_SAME }
            .flatMap {
                listOf(
                    it.userId to it.personId,
                    it.personId to it.userId,
                )
            }.toSet()
    val anchorVotes = sameLinks.groupingBy { it.personId }.eachCount()

    // Per-name, per-group, per-currency directions.
    data class Key(
        val groupId: String,
        val currency: String,
    )
    val owedToMe = mutableMapOf<String, MutableMap<Key, Long>>()
    val iOwe = mutableMapOf<String, MutableMap<Key, Long>>()
    // Anyone with a line in scope in either direction, paid back or not: the "All settled" candidates.
    val everDealt = mutableSetOf<String>()
    for (l in moneyLines) {
        if (l.creditorUserId == me && l.debtorUserId != me) {
            everDealt += l.debtorUserId
            if (l.remainingSubunits > 0) {
                val m = owedToMe.getOrPut(l.debtorUserId) { mutableMapOf() }
                m[Key(l.groupId, l.currency)] = (m[Key(l.groupId, l.currency)] ?: 0L) + l.remainingSubunits
            }
        } else if (l.debtorUserId == me && l.creditorUserId != me) {
            everDealt += l.creditorUserId
            if (l.remainingSubunits > 0) {
                val m = iOwe.getOrPut(l.creditorUserId) { mutableMapOf() }
                m[Key(l.groupId, l.currency)] = (m[Key(l.groupId, l.currency)] ?: 0L) + l.remainingSubunits
            }
        }
    }

    /** Whether [l] is part of [ids] owing the viewer ([toViewer]) or the viewer owing [ids]. */
    fun inDirection(
        l: PeopleLine,
        ids: Set<String>,
        toViewer: Boolean,
    ): Boolean =
        if (toViewer) {
            l.creditorUserId == me && l.debtorUserId in ids
        } else {
            l.debtorUserId == me && l.creditorUserId in ids
        }

    fun owedByCurrency(id: String): Map<String, Long> {
        val out = mutableMapOf<String, Long>()
        for ((k, v) in owedToMe[id].orEmpty()) out[k.currency] = (out[k.currency] ?: 0L) + v
        for ((k, v) in iOwe[id].orEmpty()) out[k.currency] = (out[k.currency] ?: 0L) - v
        return out.filterValues { it > 0L }
    }

    fun candidate(
        id: String,
        groupId: String,
    ): LinkCandidate {
        val meta = groupMeta[groupId]
        return LinkCandidate(
            userId = id,
            name = nameOf[id] ?: "Someone",
            groupId = groupId,
            groupName = meta?.first.orEmpty(),
            groupEmoji = meta?.second ?: "💸",
            owedByCurrency = owedByCurrency(id),
        )
    }

    val components = members.values.toList()

    fun representative(ids: Set<String>): String =
        ids.firstOrNull(hasAccount)
            ?: ids.maxWithOrNull(compareBy<String>({ anchorVotes[it] ?: 0 }, { -(groupsOf[it]?.size ?: 0) }).thenByDescending { it })!!

    fun directionGroups(
        ids: Set<String>,
        key: String,
        norm: String,
        toViewer: Boolean,
    ): List<PersonGroup> {
        val owed = if (toViewer) owedToMe else iOwe
        val keys = ids.flatMap { owed[it].orEmpty().keys }.toSet()
        return keys
            .mapNotNull { k ->
                val amount = ids.sumOf { owed[it]?.get(k) ?: 0L }
                if (amount <= 0) return@mapNotNull null
                val meta = groupMeta[k.groupId]
                val idHere = ids.firstOrNull { k.groupId in groupsOf[it].orEmpty() }
                val hereName = idHere?.let { nameOf[it] }
                val oldest =
                    moneyLines
                        .filter {
                            it.groupId == k.groupId && it.currency == k.currency && it.remainingSubunits > 0 &&
                                inDirection(it, ids, toViewer)
                        }.minOf { it.expenseDate }
                PersonGroup(
                    groupId = k.groupId,
                    memberUserId = idHere ?: key,
                    groupName = meta?.first.orEmpty(),
                    groupEmoji = meta?.second ?: "💸",
                    isQuick = meta?.third ?: false,
                    currency = k.currency,
                    amountSubunits = amount,
                    alias = hereName?.takeIf { normalizeName(it) != norm },
                    oldestDate = oldest,
                )
            }.sortedWith(compareByDescending<PersonGroup> { it.amountSubunits }.thenBy { it.groupName })
    }

    fun directionExpenses(
        ids: Set<String>,
        norm: String,
        toViewer: Boolean,
    ): List<PersonExpense> =
        moneyLines
            .filter { it.remainingSubunits > 0 && inDirection(it, ids, toViewer) }
            .map {
                val them = if (toViewer) it.debtorUserId else it.creditorUserId
                PersonExpense(
                    expenseId = it.expenseId,
                    groupId = it.groupId,
                    groupName = it.groupName,
                    isQuick = it.isQuick,
                    title = it.title,
                    expenseDate = it.expenseDate,
                    currency = it.currency,
                    amountSubunits = it.remainingSubunits,
                    alias = nameOf[them]?.takeIf { n -> normalizeName(n) != norm },
                )
            }.sortedWith(compareByDescending<PersonExpense> { it.expenseDate }.thenBy { it.expenseId })

    fun buildPerson(ids: Set<String>): Person {
        val key = representative(ids)
        val name = nameOf[key] ?: ids.firstNotNullOfOrNull { nameOf[it] } ?: "Someone"
        val norm = normalizeName(name)
        val groups = directionGroups(ids, key, norm, toViewer = true)
        val youOweGroups = directionGroups(ids, key, norm, toViewer = false)

        val otherNames =
            ids
                .filter { it != key }
                .flatMap { id -> groupsOf[id].orEmpty().map { candidate(id, it) } }
                .sortedBy { it.groupName }

        val namesHere = ids.mapNotNull { nameOf[it] }.map(::normalizeName).toSet()
        val matches =
            components
                .filter { other -> other !== ids && other.none { it in ids } }
                .filter { other -> other.any { nameOf[it]?.let(::normalizeName) in namesHere } }
                .filter { other -> !(other.any(hasAccount) && ids.any(hasAccount)) }
                .filter { other -> !sharesGroup(ids, other, groupsOf) }
                .filter { other -> other.none { o -> ids.any { (o to it) in notSame } } }
                .flatMap { other -> other.flatMap { id -> groupsOf[id].orEmpty().map { candidate(id, it) } } }
                .filter { it.owedByCurrency.isNotEmpty() }
                .sortedBy { it.groupName }

        return Person(
            key = key,
            name = name,
            hasAccount = ids.any(hasAccount),
            memberIds = ids,
            groupIds = ids.flatMap { groupsOf[it].orEmpty() }.toSet(),
            otherNames = otherNames,
            groups = groups,
            expenses = directionExpenses(ids, norm, toViewer = true),
            sameNameMatches = matches,
            youOweGroups = youOweGroups,
            youOweExpenses = directionExpenses(ids, norm, toViewer = false),
        )
    }

    val people = components.map(::buildPerson)
    val owing =
        people.filter { it.owesYou }.sortedWith(
            compareByDescending<Person> { it.netTotals.values.maxOrNull() ?: 0L }.thenBy { it.name },
        )
    val youOwe =
        people.filter { it.youOweThem }.sortedWith(
            compareByDescending<Person> { it.netYouOweTotals.values.maxOrNull() ?: 0L }.thenBy { it.name },
        )
    val settled =
        people
            .filter { !it.owesYou && !it.youOweThem && it.memberIds.any { id -> id in everDealt } }
            .sortedBy { it.name }
    return PeopleSummary(owing, settled, people.sortedBy { it.name.lowercase() }, youOwe, scope)
}

private fun sharesGroup(
    a: Set<String>,
    b: Set<String>,
    groupsOf: Map<String, Set<String>>,
): Boolean {
    val ga = a.flatMap { groupsOf[it].orEmpty() }.toSet()
    return b.any { id -> groupsOf[id].orEmpty().any { it in ga } }
}

/**
 * Names that can be linked to [person] ("Link other names"): typed by hand, not linked to anyone yet,
 * owing the viewer something, and in no group [person] is already in (nobody is in a group twice).
 */
fun linkPool(
    person: Person,
    summary: PeopleSummary,
): List<LinkCandidate> =
    summary.owing
        .asSequence()
        .filter { it.key != person.key && !it.hasAccount && it.memberIds.size == 1 }
        .filter { other -> other.groupIds.none { it in person.groupIds } }
        .flatMap { other ->
            other.groups.distinctBy { it.groupId }.map { g ->
                LinkCandidate(
                    userId = other.key,
                    name = other.name,
                    groupId = g.groupId,
                    groupName = g.groupName,
                    groupEmoji = g.groupEmoji,
                    owedByCurrency = other.netTotals,
                )
            }
        }.sortedWith(compareBy<LinkCandidate> { it.groupName }.thenBy { it.name })
        .toList()
