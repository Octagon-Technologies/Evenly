package app.splitevenly.domain.people

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlin.math.abs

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
 *
 * [combining] is applied as if the server had already merged those names, so a combine shows at once while
 * it waits out its Undo, and can be previewed before it is confirmed.
 *
 * [today] decides who counts as paid up long ago; null leaves nobody folded away.
 */
fun buildPeople(
    me: String,
    lines: List<PeopleLine>,
    roster: List<RosterEntry>,
    links: List<NameLink>,
    claimedBy: Map<String, String> = emptyMap(),
    scope: PeopleScope = PeopleScope.All,
    combining: List<MemberPair> = emptyList(),
    payments: List<PeoplePayment> = emptyList(),
    today: LocalDate? = null,
): PeopleSummary {
    val current = followClaims(claimedBy + combining.associate { it.fromUserId to it.toUserId })
    val becomes = combining.associate { (it.groupId to it.fromUserId) to it.toUserId }

    fun here(
        groupId: String,
        id: String,
    ) = becomes[groupId to id] ?: id
    val lines =
        lines
            .map { it.copy(debtorUserId = here(it.groupId, it.debtorUserId), creditorUserId = here(it.groupId, it.creditorUserId)) }
            .filter { it.debtorUserId != it.creditorUserId }
    val roster = roster.filter { (it.groupId to it.userId) !in becomes }
    val payments =
        payments
            .map { it.copy(fromUserId = here(it.groupId, it.fromUserId), toUserId = here(it.groupId, it.toUserId)) }
            .filter { it.fromUserId != it.toUserId }
    val moneyLines = lines.filter(scope::includes)
    val resolved = links.map { it.copy(userId = current(it.userId), personId = current(it.personId)) }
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
    val activeIn = roster.map { it.userId to it.groupId }.toSet()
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
    // Anyone with a line in scope in either direction, paid back or not: the "Paid up" candidates.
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
            .map { it.toExpense(norm, youOwe = !toViewer, nameOf) }
            .sortedWith(NEWEST_EXPENSE_FIRST)

    fun paidExpenses(
        ids: Set<String>,
        norm: String,
    ): List<PersonExpense> =
        moneyLines
            .filter { it.remainingSubunits <= 0 && it.owedSubunits > 0 }
            .mapNotNull {
                val youOwe = inDirection(it, ids, toViewer = false)
                if (!youOwe && !inDirection(it, ids, toViewer = true)) return@mapNotNull null
                it.toExpense(norm, youOwe, nameOf).copy(amountSubunits = it.owedSubunits, paid = true)
            }.sortedWith(NEWEST_EXPENSE_FIRST)

    /** A one-time split never gets another expense to use the money on, so any real group comes first. */
    fun extraHome(
        ids: Set<String>,
        key: String,
    ): ExtraHome? =
        moneyLines
            .filter { !it.isExtra && (inDirection(it, ids, toViewer = true) || inDirection(it, ids, toViewer = false)) }
            .maxWithOrNull(compareBy<PeopleLine> { !it.isQuick }.thenBy { it.expenseDate }.thenBy { it.expenseId })
            ?.let { l -> ExtraHome(l.groupId, ids.firstOrNull { l.groupId in groupsOf[it].orEmpty() } ?: key, l.currency) }

    val paymentsInScope =
        payments
            .filter {
                when (scope) {
                    PeopleScope.All -> true
                    PeopleScope.OneTime -> groupMeta[it.groupId]?.third == true
                    is PeopleScope.Group -> it.groupId == scope.groupId
                }
            }.groupBy { current(if (it.fromUserId == me) it.toUserId else it.fromUserId) }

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
            accountId = ids.firstOrNull(hasAccount),
            memberships = ids.flatMap { id -> groupsOf[id].orEmpty().map { Membership(id, it, active = (id to it) in activeIn) } },
            otherNames = otherNames,
            groups = groups,
            expenses = directionExpenses(ids, norm, toViewer = true),
            sameNameMatches = matches,
            youOweGroups = youOweGroups,
            youOweExpenses = directionExpenses(ids, norm, toViewer = false),
            paidExpenses = paidExpenses(ids, norm),
            extraHome = extraHome(ids, key),
            lastPayment = foldLinked(me, ids.flatMap { paymentsInScope[it].orEmpty() }).maxByOrNull { it.settledAt },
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
            .sortedWith(compareByDescending<Person> { it.lastActiveDay() }.thenBy { it.name })
    val cutoff = today?.minus(DatePeriod(days = RECENTLY_SETTLED_DAYS))?.toString()
    val earlier = if (cutoff == null) emptyList() else settled.filter { it.lastActiveDay() < cutoff }
    return PeopleSummary(owing, settled, people.sortedBy { it.name.lowercase() }, youOwe, scope, earlier)
}

/** Each netted payment as one entry holding the cash that changed hands, not the larger row it was written as. */
private fun foldLinked(
    me: String,
    payments: List<PeoplePayment>,
): List<PeoplePayment> {
    val (linked, plain) = payments.partition { it.linkId != null }
    return plain +
        linked.groupBy { it.linkId }.values.map { rows ->
            val net = rows.sumOf { if (it.fromUserId == me) it.amountSubunits else -it.amountSubunits }
            val cashRows = rows.filter { (it.fromUserId == me) == (net > 0) }.ifEmpty { rows }
            val main = cashRows.maxBy { it.amountSubunits }
            if (net == 0L) main else main.copy(amountSubunits = abs(net))
        }
}

/**
 * The day that places a paid-up person: their newest payment, or a newer expense that evened things out. Expenses
 * already paid only count when no payment is on record, since the payment is what cleared them.
 */
private fun Person.lastActiveDay(): String {
    val open = (expenses + youOweExpenses).maxOfOrNull { it.expenseDate }
    val day = listOfNotNull(lastPayment?.day, open).maxOrNull() ?: paidExpenses.maxOfOrNull { it.expenseDate }
    return day?.take(ISO_DAY_LENGTH).orEmpty()
}

private const val ISO_DAY_LENGTH = 10

private val NEWEST_EXPENSE_FIRST = compareByDescending<PersonExpense> { it.expenseDate }.thenBy { it.expenseId }

private fun PeopleLine.toExpense(
    norm: String,
    youOwe: Boolean,
    nameOf: Map<String, String>,
): PersonExpense =
    PersonExpense(
        expenseId = expenseId,
        groupId = groupId,
        groupName = groupName,
        isQuick = isQuick,
        title = title,
        expenseDate = expenseDate,
        currency = currency,
        amountSubunits = remainingSubunits,
        alias = nameOf[if (youOwe) creditorUserId else debtorUserId]?.takeIf { n -> normalizeName(n) != norm },
        youOwe = youOwe,
        isExtra = isExtra,
        coveredSubunits = coveredSubunits,
        owedSubunits = owedSubunits.coerceAtLeast(remainingSubunits),
    )

private fun sharesGroup(
    a: Set<String>,
    b: Set<String>,
    groupsOf: Map<String, Set<String>>,
): Boolean {
    val ga = a.flatMap { groupsOf[it].orEmpty() }.toSet()
    return b.any { id -> groupsOf[id].orEmpty().any { it in ga } }
}
