package app.splitevenly.domain.people

import app.splitevenly.domain.group.BillPeople

/** One of a person's names in one group. */
data class Membership(
    val userId: String,
    val groupId: String,
    /** False once they were removed: their old bills still name them. */
    val active: Boolean,
)

/** In [groupId], the typed-in name [fromUserId] becomes [toUserId] for everyone there. */
data class MemberPair(
    val groupId: String,
    val fromUserId: String,
    val toUserId: String,
)

/**
 * What combining two people writes (`docs/features/combine-people.md`). A group both are in really merges
 * them, on the server ([pairs]); with no such group the viewer's own name link ([link]) is all it takes.
 */
data class CombinePlan(
    val pairs: List<MemberPair>,
    /** (typed-in name, the person it is). Null when [pairs] already joins the two. */
    val link: Pair<String, String>?,
)

/** Who the person on screen could also be, in the order the picker shows them. */
data class CombineChoices(
    /** The viewer themself: not offered once this person has an account of their own. */
    val you: Boolean,
    val sameName: List<Person>,
    val sameGroup: List<Person>,
    val everyoneElse: List<Person>,
    /** Left out because both sides have accounts, which makes them two people. */
    val withAccounts: List<Person>,
)

/**
 * An earlier "Different people" is deliberately not checked: undoing that answer is what the picker is for.
 */
fun combineChoices(
    person: Person,
    everyone: List<Person>,
): CombineChoices {
    val others = everyone.filter { it.key != person.key && it.memberIds.none { id -> id in person.memberIds } }
    val (withAccounts, pickable) = others.partition { person.hasAccount && it.hasAccount }
    val names = person.knownNames()
    val (sameName, rest) = pickable.partition { o -> o.knownNames().any { it in names } }
    val (sameGroup, everyoneElse) = rest.partition { o -> o.groupIds.any { it in person.groupIds } }
    val byName = compareBy<Person> { normalizeName(it.name) }.thenBy { it.key }
    return CombineChoices(
        you = !person.hasAccount,
        sameName = sameName.sortedWith(byName),
        sameGroup = sameGroup.sortedWith(byName),
        everyoneElse = everyoneElse.sortedWith(byName),
        withAccounts = withAccounts.sortedWith(byName),
    )
}

private fun Person.knownNames(): Set<String> = (otherNames.map { it.name } + name).map(::normalizeName).toSet()

/** Makes [other] and [person] one. [person] is the page it started from, so its names win a tie. */
fun planCombine(
    person: Person,
    other: Person,
): CombinePlan {
    val (keep, retire) = if (other.hasAccount) other to person else person to other
    val pairs =
        retire.memberships.flatMap { r ->
            keep.memberships.filter { it.groupId == r.groupId }.map { k ->
                // The server keeps only someone still in the group. An account is never the one retired.
                val swap = r.active && !k.active && k.userId != keep.accountId
                if (swap) MemberPair(r.groupId, k.userId, r.userId) else MemberPair(r.groupId, r.userId, k.userId)
            }
        }
    val link = if (pairs.isEmpty()) retire.key to keep.key else null
    return CombinePlan(pairs, link)
}

/** Every name [person] goes by is the viewer, [me]. */
fun planCombineWithMe(
    person: Person,
    me: String,
): CombinePlan = CombinePlan(person.memberships.map { MemberPair(it.groupId, it.userId, me) }, link = null)

/** Bills both sides of a pair are on: their shares are worked out again, so no total can be promised yet. */
fun billsWithBoth(
    plan: CombinePlan,
    bills: List<BillPeople>,
): Int =
    bills.count { bill ->
        val on = bill.people.map { it.userId }.toSet()
        plan.pairs.any { it.groupId == bill.groupId && it.fromUserId in on && it.toUserId in on }
    }

/**
 * Follows a name through every claim and combine it went through. [claimedBy] is one hop per name, and a
 * name combined into another typed-in name can itself be claimed later.
 */
internal fun followClaims(claimedBy: Map<String, String>): (String) -> String =
    { id ->
        var at = id
        val seen = mutableSetOf(id)
        while (true) {
            val next = claimedBy[at] ?: break
            if (!seen.add(next)) break
            at = next
        }
        at
    }
