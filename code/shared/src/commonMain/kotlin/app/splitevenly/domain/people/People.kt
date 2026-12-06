package app.splitevenly.domain.people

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
 * One direction between the viewer and a person in one group, in one currency. In [Person.groups] it is
 * what they owe the viewer (that group's "Owes you" row); in [Person.youOweGroups], what the viewer owes them.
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

/** In a group where they owe you, what you also owe them there. Shown beside, never subtracted (D-02). */
data class PersonOffset(
    val groupId: String,
    val groupName: String,
    val currency: String,
    val amountSubunits: Long,
)

/** A name in one group, for the "Same name elsewhere" card and the Link other names pool. */
data class LinkCandidate(
    val userId: String,
    val name: String,
    val groupId: String,
    val groupName: String,
    val groupEmoji: String,
    /** What this name owes the viewer, per currency. */
    val owedByCurrency: Map<String, Long>,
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
    val offsets: List<PersonOffset>,
    /** Exact same-name matches waiting for a Link or No. */
    val sameNameMatches: List<LinkCandidate>,
    /** What the viewer owes them, per group and currency. Never netted against [groups] (D-02). */
    val youOweGroups: List<PersonGroup> = emptyList(),
    /** The expenses behind [youOweGroups]. */
    val youOweExpenses: List<PersonExpense> = emptyList(),
) {
    /** Total owed per currency. Never summed across currencies. */
    val totals: Map<String, Long> =
        groups.groupBy { it.currency }.mapValues { (_, g) -> g.sumOf { it.amountSubunits } }

    /** What the viewer owes them, per currency. */
    val youOweTotals: Map<String, Long> =
        youOweGroups.groupBy { it.currency }.mapValues { (_, g) -> g.sumOf { it.amountSubunits } }

    val owesYou: Boolean get() = groups.isNotEmpty()

    val youOweThem: Boolean get() = youOweGroups.isNotEmpty()
}

/**
 * The People tab for one [scope]. A person can be in both [owing] and [youOwe]: the two directions are
 * never netted (D-02), across groups or inside one.
 */
data class PeopleSummary(
    /** People who owe the viewer something in [scope]. */
    val owing: List<Person>,
    /** People with history in [scope] and nothing outstanding in either direction. */
    val settled: List<Person>,
    /** Everyone in the viewer's groups, owing or not: the "People you know" source when adding someone. */
    val everyone: List<Person> = owing + settled,
    /** People the viewer owes something in [scope]. */
    val youOwe: List<Person> = emptyList(),
    val scope: PeopleScope = PeopleScope.All,
) {
    /** Owed to the viewer, per currency. */
    val totals: Map<String, Long> =
        owing.flatMap { it.groups }.groupBy { it.currency }.mapValues { (_, g) -> g.sumOf { it.amountSubunits } }

    /** Owed by the viewer, per currency. */
    val youOweTotals: Map<String, Long> =
        youOwe.flatMap { it.youOweGroups }.groupBy { it.currency }.mapValues { (_, g) -> g.sumOf { it.amountSubunits } }
}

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
 * A person's amount in a group is what they owe the viewer there in that currency, so it always equals
 * that group's "Owes you" row; what the viewer owes them is [Person.youOweGroups], the "You owe" row.
 * Nothing is netted (D-02): not inside a group and not across groups.
 *
 * [scope] narrows every amount, list and total to one group or to one-time splits. Who is the same person
 * is still decided over every group, so a filtered view never splits someone the All view keeps whole.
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
        return out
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
        // The older People screen shows what you owe them beside a group where they owe you. Kept until
        // the screen reads youOweGroups instead.
        val offsets =
            groups.mapNotNull { g ->
                val reverse = ids.sumOf { iOwe[it]?.get(Key(g.groupId, g.currency)) ?: 0L }
                if (reverse > 0) PersonOffset(g.groupId, g.groupName, g.currency, reverse) else null
            }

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
            offsets = offsets,
            sameNameMatches = matches,
            youOweGroups = youOweGroups,
            youOweExpenses = directionExpenses(ids, norm, toViewer = false),
        )
    }

    val people = components.map(::buildPerson)
    val owing =
        people.filter { it.owesYou }.sortedWith(
            compareByDescending<Person> { it.totals.values.maxOrNull() ?: 0L }.thenBy { it.name },
        )
    val youOwe =
        people.filter { it.youOweThem }.sortedWith(
            compareByDescending<Person> { it.youOweTotals.values.maxOrNull() ?: 0L }.thenBy { it.name },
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
                    owedByCurrency = other.totals,
                )
            }
        }.sortedWith(compareBy<LinkCandidate> { it.groupName }.thenBy { it.name })
        .toList()
