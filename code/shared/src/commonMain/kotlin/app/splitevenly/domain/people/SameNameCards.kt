package app.splitevenly.domain.people

/** A group as the "Same person?" card names it. */
data class GroupLabel(
    val groupId: String,
    val name: String,
    val emoji: String,
    val isQuick: Boolean,
    /** The group's own currency, what its balances show in until someone picks another. */
    val currency: String = "USD",
)

/** One person on a "Same person?" card, with every group they are in. */
data class SameNameMember(
    val personKey: String,
    val groups: List<GroupLabel>,
    /** What they owe the viewer on balance, per currency; empty when nothing. */
    val owedByCurrency: Map<String, Long>,
)

/**
 * One "Same person?" card on the People list: people whose hand-typed names match exactly across
 * different groups. [members] is never shorter than two, and its first entry is the one the others link to.
 */
data class SameNameCard(
    val name: String,
    val members: List<SameNameMember>,
) {
    /** Stable across recompositions while the same people are on the card. */
    val key: String get() = members.joinToString("|") { it.personKey }
}

/**
 * Groups the person-page same-name matches into one card per name for the People list.
 *
 * Matching is not redone here: two people go on one card only if one already lists the other in
 * [Person.sameNameMatches], which already holds every rule (exact name, hand-typed only, never two
 * accounts, never two people in one group, nothing ruled out with NOT_SAME). A third person joins a card
 * only if that holds against everyone already on it, so "Link these N people" never writes a link
 * [buildPeople] would then ignore. The relation is taken in either direction because a match is only
 * listed when the matched name owes the viewer.
 *
 * [labels] names each group id; a group missing from it is left off the card's group list.
 */
fun sameNameCards(
    summary: PeopleSummary,
    labels: Map<String, GroupLabel>,
): List<SameNameCard> {
    val people = summary.everyone
    val personOf = mutableMapOf<String, Person>()
    people.forEach { p -> p.memberIds.forEach { personOf[it] = p } }

    // person key -> (matched person key -> the matched name as typed)
    val matched = mutableMapOf<String, MutableMap<String, String>>()
    for (p in people) {
        for (m in p.sameNameMatches) {
            val other = personOf[m.userId] ?: continue
            if (other.key == p.key) continue
            matched.getOrPut(p.key) { mutableMapOf() }[other.key] = m.name
            matched.getOrPut(other.key) { mutableMapOf() }.getOrPut(p.key) { p.name }
        }
    }

    fun related(
        a: String,
        b: String,
    ) = matched[a]?.containsKey(b) == true

    // An account first, so names typed by hand attach to the real person; then who owes most.
    val order =
        people
            .filter { matched.containsKey(it.key) }
            .sortedWith(
                compareByDescending<Person> { it.hasAccount }
                    .thenByDescending { it.netTotals.values.maxOrNull() ?: 0L }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.key },
            )
    val placed = mutableSetOf<String>()
    val cards = mutableListOf<SameNameCard>()
    for (anchor in order) {
        if (anchor.key in placed) continue
        val cluster = mutableListOf(anchor)
        for (q in order) {
            if (q.key in placed || cluster.any { it.key == q.key }) continue
            if (cluster.all { related(it.key, q.key) }) cluster += q
        }
        if (cluster.size < 2) continue
        cluster.forEach { placed += it.key }
        val typed = cluster.drop(1).mapNotNull { matched[anchor.key]?.get(it.key) }
        cards +=
            SameNameCard(
                name = typed.firstOrNull() ?: anchor.name,
                members =
                    cluster.map { p ->
                        SameNameMember(
                            personKey = p.key,
                            groups = p.groupIds.mapNotNull { labels[it] }.sortedBy { it.name.lowercase() },
                            owedByCurrency = p.netTotals,
                        )
                    },
            )
    }
    return cards.sortedBy { it.name.lowercase() }
}

/**
 * The NOT_SAME rows that keep a dismissed card from coming back: every pair on it, as (userId, personKey).
 * One row per pair is enough because [buildPeople] reads NOT_SAME in both directions.
 */
fun dismissPairs(card: SameNameCard): List<Pair<String, String>> {
    val keys = card.members.map { it.personKey }
    return keys.indices.flatMap { i -> (i + 1 until keys.size).map { j -> keys[j] to keys[i] } }
}
