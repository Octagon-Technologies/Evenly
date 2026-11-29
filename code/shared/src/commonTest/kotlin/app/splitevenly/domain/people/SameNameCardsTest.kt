package app.splitevenly.domain.people

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SameNameCardsTest {
    private val me = "me"

    private fun line(
        group: String,
        debtor: String,
        amount: Long = 1000,
    ) = PeopleLine(group, group.title(), "💸", false, "$group-$debtor", "Dinner", "2026-11-01", "USD", debtor, me, amount)

    private fun member(
        group: String,
        id: String,
        name: String,
        placeholder: Boolean = true,
    ) = RosterEntry(group, group.title(), "💸", id, name, placeholder)

    private fun String.title() = replaceFirstChar { it.uppercase() }

    private fun cards(
        entries: List<RosterEntry>,
        lines: List<PeopleLine> = entries.map { line(it.groupId, it.userId) },
        links: List<NameLink> = emptyList(),
    ): List<SameNameCard> {
        val roster = entries + entries.map { it.groupId }.distinct().map { member(it, me, "Me", false) }
        val labels = roster.associate { it.groupId to GroupLabel(it.groupId, it.groupName, it.groupEmoji, false) }
        return sameNameCards(buildPeople(me, lines, roster, links), labels)
    }

    @Test
    fun sameHandTypedNameInTwoGroupsIsOneCard() {
        val card = cards(listOf(member("trip", "b1", "Bob"), member("home", "b2", " bob "))).single()
        assertEquals(setOf("b1", "b2"), card.members.map { it.personKey }.toSet())
        assertEquals(listOf("Home", "Trip"), card.members.flatMap { m -> m.groups.map { it.name } }.sorted())
    }

    @Test
    fun oneCardPerName() {
        val result =
            cards(
                listOf(
                    member("trip", "b1", "Bob"),
                    member("home", "b2", "Bob"),
                    member("trip", "a1", "Ann"),
                    member("home", "a2", "Ann"),
                ),
            )
        assertEquals(listOf("Ann", "Bob"), result.map { it.name })
        assertTrue(result.all { it.members.size == 2 })
    }

    @Test
    fun threeGroupsMakeOneCardOfThree() {
        val card = cards(listOf(member("trip", "b1", "Bob"), member("home", "b2", "Bob"), member("work", "b3", "Bob"))).single()
        assertEquals(3, card.members.size)
        assertEquals(3, dismissPairs(card).size)
    }

    @Test
    fun twoNamesInTheSameGroupNeverShareACard() {
        val result = cards(listOf(member("trip", "b1", "Bob"), member("trip", "b2", "Bob"), member("home", "b3", "Bob")))
        // b3 can match either Trip Bob, but never both, so the card holds two people and leaves one out.
        result.forEach { card -> assertEquals(2, card.members.size) }
        assertTrue(result.none { c -> c.members.map { it.personKey }.containsAll(listOf("b1", "b2")) })
    }

    @Test
    fun twoAccountsAreNeverACard() {
        assertEquals(emptyList(), cards(listOf(member("trip", "u1", "Bob", false), member("home", "u2", "Bob", false))))
    }

    @Test
    fun anAccountLeadsTheCardSoNamesLinkToIt() {
        val card = cards(listOf(member("home", "b2", "Bob"), member("trip", "u1", "Bob", false))).single()
        assertEquals("u1", card.members.first().personKey)
    }

    @Test
    fun differentNamesAreNotMatched() {
        assertEquals(emptyList(), cards(listOf(member("trip", "b1", "Bob"), member("home", "b2", "Bobby"))))
    }

    @Test
    fun dismissedCardDoesNotComeBack() {
        val entries = listOf(member("trip", "b1", "Bob"), member("home", "b2", "Bob"), member("work", "b3", "Bob"))
        val card = cards(entries).single()
        val notSame = dismissPairs(card).mapIndexed { i, (u, p) -> NameLink("n$i", u, p, LinkKind.NOT_SAME) }
        assertEquals(emptyList(), cards(entries, links = notSame))
    }

    @Test
    fun linkedCardDoesNotComeBack() {
        val entries = listOf(member("trip", "b1", "Bob"), member("home", "b2", "Bob"), member("work", "b3", "Bob"))
        val card = cards(entries).single()
        val anchor = card.members.first().personKey
        val same = card.members.drop(1).mapIndexed { i, m -> NameLink("s$i", m.personKey, anchor, LinkKind.SAME) }
        assertEquals(emptyList(), cards(entries, links = same))
    }

    @Test
    fun nobodyOwingMeansNoCard() {
        val entries = listOf(member("trip", "b1", "Bob"), member("home", "b2", "Bob"))
        assertEquals(emptyList(), cards(entries, lines = emptyList()))
    }
}
