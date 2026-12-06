package app.splitevenly.domain.group

import app.splitevenly.domain.people.LinkKind
import app.splitevenly.domain.people.NameLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Cases follow docs/features/make-group-from-bills.md §2.5. */
class MakeGroupTest {
    private val me = "me"
    private val you = BillPerson(me, "Andrew", isPlaceholder = false, createdAt = 0)

    private fun typed(
        id: String,
        name: String,
        at: Long = 1,
    ) = BillPerson(id, name, isPlaceholder = true, createdAt = at)

    private fun account(
        id: String,
        name: String,
    ) = BillPerson(id, name, isPlaceholder = false, createdAt = 0)

    private fun bill(
        id: String,
        at: Long,
        vararg people: BillPerson,
        title: String = "Bill $id",
    ) = BillPeople("g$id", id, title, "2026-11-${(10 + at).toString().padStart(2, '0')}", at, listOf(you) + people)

    private var linkSeq = 0

    private fun same(
        a: String,
        b: String,
    ) = NameLink("l${linkSeq++}", a, b, LinkKind.SAME)

    private fun notSame(
        a: String,
        b: String,
    ) = NameLink("l${linkSeq++}", a, b, LinkKind.NOT_SAME)

    // Dinner (bob1, tom1) and Uber (bob2, tom2), the Uber names picked from the suggestions.
    private val dinner = bill("d", 1, typed("bob1", "Bob", 1), typed("tom1", "Tom", 1), title = "Dinner at Nopa")
    private val uber = bill("u", 2, typed("bob2", "Bob", 2), typed("tom2", "Tom", 2), title = "Uber to the airport")
    private val pickedLinks = listOf(same("bob2", "bob1"), same("tom2", "tom1"))

    private fun suggestions(
        bills: List<BillPeople>,
        links: List<NameLink>,
        dismissals: List<SuggestionDismissal> = emptyList(),
    ) = groupSuggestions(bills, me, personKeys(bills, links), dismissals)

    @Test
    fun `1 names picked from the suggestions make the same people`() {
        val s = suggestions(listOf(dinner, uber), pickedLinks)
        assertEquals(1, s.size)
        assertEquals(listOf("u", "d"), s.single().bills.map { it.expenseId })
    }

    @Test
    fun `2 equal names without links are not one person`() {
        val keys = personKeys(listOf(dinner, uber), emptyList())
        assertEquals(Overlap.NONE, overlap(peopleOf(dinner, me, keys), peopleOf(uber, me, keys)))
        assertTrue(suggestions(listOf(dinner, uber), emptyList()).isEmpty())
    }

    @Test
    fun `3 a larger set is some of the same people`() {
        val trip = bill("t", 3, typed("bob3", "Bob", 3), typed("tom3", "Tom", 3), typed("henry", "Henry", 3))
        val links = pickedLinks + listOf(same("bob3", "bob1"), same("tom3", "tom1"))
        val bills = listOf(dinner, uber, trip)
        val sections = sectionBills(dinner, bills, me, personKeys(bills, links))
        assertEquals(listOf("u"), sections.same.map { it.expenseId })
        assertEquals(listOf("t"), sections.some.map { it.expenseId })
        assertEquals(1, suggestions(bills, links).size)
    }

    @Test
    fun `4 no shared person goes under other bills`() {
        val ann = bill("a", 3, typed("ann", "Ann", 3))
        val bills = listOf(dinner, ann)
        val sections = sectionBills(dinner, bills, me, personKeys(bills, emptyList()))
        assertEquals(listOf("a"), sections.other.map { it.expenseId })
        assertTrue(sections.same.isEmpty() && sections.some.isEmpty())
    }

    @Test
    fun `5 an account and a typed name of the same name stay apart without a link`() {
        val a = bill("a", 1, account("bobAcc", "Bob"))
        val b = bill("b", 2, typed("bobTyped", "Bob"))
        val keys = personKeys(listOf(a, b), emptyList())
        assertEquals(Overlap.NONE, overlap(peopleOf(a, me, keys), peopleOf(b, me, keys)))
    }

    @Test
    fun `6 a linked typed name matches the account but is never folded into it`() {
        val a = bill("a", 1, account("bobAcc", "Bob"))
        val b = bill("b", 2, typed("bobTyped", "Bob"))
        val bills = listOf(a, b)
        val keys = personKeys(bills, listOf(same("bobTyped", "bobAcc")))
        assertEquals(Overlap.SAME, overlap(peopleOf(a, me, keys), peopleOf(b, me, keys)))
        assertTrue(identityPlan(bills, me, keys).isEmpty())
    }

    @Test
    fun `7 not-same wins over a same link`() {
        val links = listOf(notSame("bob2", "bob1"), same("bob2", "bob1"))
        val keys = personKeys(listOf(dinner, uber), links)
        assertTrue(keys["bob1"] != keys["bob2"])
    }

    @Test
    fun `9 two accounts are never one person`() {
        val a = bill("a", 1, account("bobA", "Bob"))
        val b = bill("b", 2, account("bobB", "Bob"))
        val keys = personKeys(listOf(a, b), listOf(same("bobA", "bobB")))
        assertTrue(keys["bobA"] != keys["bobB"])
    }

    @Test
    fun `two people of one group are never joined`() {
        val party = BillPeople("g1", "x", "Party", "2026-11-12", 1, listOf(you, typed("sam1", "Sam"), typed("sam2", "Sam")))
        val keys = personKeys(listOf(party), listOf(same("sam2", "sam1")))
        assertTrue(keys["sam1"] != keys["sam2"])
    }

    @Test
    fun `10 a bill with only the viewer is never suggested`() {
        val alone = bill("a", 1)
        val alone2 = bill("b", 2)
        assertTrue(suggestions(listOf(alone, alone2), emptyList()).isEmpty())
        assertEquals(Overlap.NONE, overlap(emptySet(), emptySet()))
    }

    @Test
    fun `12 three bills with the same people make one suggestion`() {
        val third = bill("t", 3, typed("bob3", "Bob", 3), typed("tom3", "Tom", 3))
        val links = pickedLinks + listOf(same("bob3", "bob2"), same("tom3", "tom2"))
        val s = suggestions(listOf(dinner, uber, third), links)
        assertEquals(1, s.size)
        assertEquals(3, s.single().bills.size)
    }

    @Test
    fun `13 not now returns with a new bill and never does not`() {
        val key = suggestions(listOf(dinner, uber), pickedLinks).single().key
        val notNow = listOf(SuggestionDismissal(key, DismissKind.NOT_NOW, setOf("d", "u")))
        assertTrue(suggestions(listOf(dinner, uber), pickedLinks, notNow).isEmpty())

        val third = bill("t", 3, typed("bob3", "Bob", 3), typed("tom3", "Tom", 3))
        val links = pickedLinks + listOf(same("bob3", "bob1"), same("tom3", "tom1"))
        assertEquals(3, suggestions(listOf(dinner, uber, third), links, notNow).single().bills.size)
        // One bill deleted and another added: same count, still new.
        assertEquals(1, suggestions(listOf(dinner, third), links, notNow).size)

        val never = listOf(SuggestionDismissal(key, DismissKind.NEVER, setOf("d", "u")))
        assertTrue(suggestions(listOf(dinner, uber, third), links, never).isEmpty())
    }

    @Test
    fun `14 the viewer is never in a set`() {
        val keys = personKeys(listOf(dinner), emptyList())
        assertFalse(peopleOf(dinner, me, keys).any { it.contains(me) })
    }

    @Test
    fun `15 the oldest placeholder survives a fold`() {
        val third = bill("t", 3, typed("bob3", "Bob", 3))
        val bills = listOf(uber, dinner, third)
        val keys = personKeys(bills, pickedLinks + same("bob3", "bob2"))
        assertEquals(
            listOf(Fold("bob2", "bob1"), Fold("bob3", "bob1"), Fold("tom2", "tom1")),
            identityPlan(bills, me, keys),
        )
    }

    @Test
    fun `15b a fold that would collide on one share is refused`() {
        val party = BillPeople("g1", "x", "Party", "2026-11-12", 1, listOf(typed("sam1", "Sam"), typed("sam2", "Sam")))
        val forced = mapOf("sam1" to "p:sam1", "sam2" to "p:sam1")
        assertFailsWith<IllegalArgumentException> { identityPlan(listOf(party), me, forced) }
    }

    @Test
    fun `16 suggestion key ignores order`() {
        assertEquals(suggestionKey(setOf("b", "a")), suggestionKey(linkedSetOf("a", "b")))
    }

    @Test
    fun `17 split back stays until the group is used`() {
        val moved = setOf("d", "u")
        assertTrue(canSplitBack(moved, moved, emptyList()))
        assertTrue(canSplitBack(moved, moved, listOf(AllocationRef("s1", "d"))))
        assertFalse(canSplitBack(moved, moved + "new", emptyList()))
        assertFalse(canSplitBack(moved, moved, listOf(AllocationRef("s1", "d"), AllocationRef("s1", "u"))))
    }

    @Test
    fun `18 name suggestions are one per person newest bill first and capped`() {
        val third = bill("t", 3, typed("bob3", "Bob", 3), title = "Pizza")
        val samBill = bill("s", 4, typed("sam", "Sam", 4), title = "Lunch")
        val bills = listOf(dinner, uber, third, samBill)
        val keys = personKeys(bills, pickedLinks)
        val s = nameSuggestions(" bo", me, bills, keys)
        // bob3 is a different identity from bob1 + bob2, but the same letters make one row: the newest, Pizza.
        assertEquals(listOf("Pizza"), s.map { it.billTitle })
        assertEquals("bob3", s.single().userId)
        assertEquals("2026-11-13", s.single().billDate)
        assertTrue(nameSuggestions("", me, bills, keys).isEmpty())
        assertEquals(1, nameSuggestions("b", me, bills, keys, limit = 1).size)
    }

    @Test
    fun `18c names that differ only by case are one row`() {
        val older = bill("o", 1, typed("p1", "Purity", 1), title = "Late dinner")
        val newer = bill("n", 2, typed("p2", "purity ", 2), title = "groceries")
        val bills = listOf(older, newer)
        val s = nameSuggestions("pur", me, bills, personKeys(bills, emptyList()))
        assertEquals(listOf("p2"), s.map { it.userId })
    }

    @Test
    fun `18d a row lists groups before one-time bills newest first`() {
        val chicago =
            BillPeople("gc", "c", "Late dinner at McDonald's", "2026-11-20", 2, listOf(you, typed("p1", "Purity")))
                .copy(groupName = "Chicago with Bae", groupEmoji = "⛰️")
        val chicagoAgain =
            BillPeople("gc", "c2", "Museum", "2026-11-21", 3, listOf(you, typed("p1", "Purity")))
                .copy(groupName = "Chicago with Bae", groupEmoji = "⛰️")
        val heirloom =
            BillPeople("gh", "h", "Rent", "2026-11-22", 4, listOf(you, typed("p3", "Pookie")))
                .copy(groupName = "heirloom group", groupEmoji = "🏝️")
        val groceries =
            BillPeople("gq", "q", "groceries", "2026-11-30", 5, listOf(you, typed("p2", "Purity")), isOneTime = true)
                .copy(groupName = "groceries", groupEmoji = "🧾")
        val bills = listOf(chicago, chicagoAgain, heirloom, groceries)
        // p3 goes by "Pookie" in heirloom group but is linked, so that group is still one of hers.
        val keys = personKeys(bills, listOf(same("p2", "p1"), same("p3", "p1")))
        val s = nameSuggestions("pu", me, bills, keys).single()
        assertEquals(
            listOf(
                SuggestionPlace("heirloom group", "🏝️"),
                SuggestionPlace("Chicago with Bae", "⛰️"),
                SuggestionPlace("groceries", "🧾", "2026-11-30"),
            ),
            s.places,
        )
    }

    @Test
    fun `18b accounts and the viewer are not suggested`() {
        val a = bill("a", 1, account("bobAcc", "Bob"))
        val bills = listOf(a)
        assertTrue(nameSuggestions("an", me, bills, personKeys(bills, emptyList())).isEmpty())
        assertTrue(nameSuggestions("bob", me, bills, personKeys(bills, emptyList())).isEmpty())
    }

    @Test
    fun `19 a new person is marked not-same against shown people of exactly that name`() {
        val sams =
            listOf(
                NameSuggestion("p:s1", "s1", "Sam", "Uber", "2026-11-19"),
                NameSuggestion("p:s2", "s2", "sam ", "Nopa", "2026-11-12"),
                NameSuggestion("p:s3", "s3", "Samantha", "Lunch", "2026-11-01"),
            )
        assertEquals(listOf("s1", "s2"), newPersonNotSameTargets("Sam", sams))
    }
}
