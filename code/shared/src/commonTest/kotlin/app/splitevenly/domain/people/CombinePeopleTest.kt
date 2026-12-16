package app.splitevenly.domain.people

import app.splitevenly.domain.group.BillPeople
import app.splitevenly.domain.group.BillPerson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CombinePeopleTest {
    private val me = "me"

    private fun line(
        group: String,
        debtor: String,
        creditor: String,
        amount: Long,
    ) = PeopleLine(group, group, "🏠", false, "$group-$debtor-$creditor", "Bill", "2026-12-01", "USD", debtor, creditor, amount)

    private fun member(
        group: String,
        id: String,
        name: String,
        account: Boolean = false,
    ) = RosterEntry(group, group, "🏠", id, name, isPlaceholder = !account)

    private val roster =
        listOf(
            member("flat", me, "Me", account = true),
            member("flat", "maya1", "Maya"),
            member("flat", "kofi", "Kofi"),
            member("flat", "mayar", "Maya R."),
            member("lisbon", me, "Me", account = true),
            member("lisbon", "maya2", "maya"),
            member("lisbon", "wilson", "Wilson", account = true),
        )
    private val lines =
        listOf(
            line("flat", me, "maya1", 8000),
            line("lisbon", "maya2", me, 5000),
            line("flat", "mayar", me, 1000),
            line("lisbon", "wilson", me, 700),
        )

    private fun people(
        links: List<NameLink> = emptyList(),
        combining: List<MemberPair> = emptyList(),
        claimedBy: Map<String, String> = emptyMap(),
    ) = buildPeople(me, lines, roster, links, claimedBy, combining = combining)

    private fun PeopleSummary.person(id: String) = everyone.single { id in it.memberIds }

    @Test
    fun picksSameNameThenSameGroupThenEveryoneElse() {
        val all = people()
        val choices = combineChoices(all.person("maya1"), all.everyone)
        assertTrue(choices.you)
        assertEquals(listOf("maya2"), choices.sameName.map { it.key })
        assertEquals(listOf("kofi", "mayar"), choices.sameGroup.map { it.key })
        assertEquals(listOf("wilson"), choices.everyoneElse.map { it.key })
        assertTrue(choices.withAccounts.isEmpty())
    }

    @Test
    fun anAnswerOfDifferentPeopleDoesNotHideThem() {
        val all = people(listOf(NameLink("n", "maya2", "maya1", LinkKind.NOT_SAME)))
        assertEquals(listOf("maya2"), combineChoices(all.person("maya1"), all.everyone).sameName.map { it.key })
    }

    @Test
    fun twoAccountsAreNamedAsLeftOutAndYouAreNotOffered() {
        val all = buildPeople(me, lines, roster + member("flat", "ann", "Ann", account = true), emptyList())
        val choices = combineChoices(all.person("wilson"), all.everyone)
        assertFalse(choices.you)
        assertEquals(listOf("ann"), choices.withAccounts.map { it.key })
        assertTrue((choices.sameName + choices.sameGroup + choices.everyoneElse).none { it.key == "ann" })
    }

    @Test
    fun differentGroupsNeedOnlyALinkAndNetOut() {
        val all = people()
        val plan = planCombine(all.person("maya1"), all.person("maya2"))
        assertEquals(CombinePlan(emptyList(), "maya2" to "maya1"), plan)
        val (user, person) = plan.link!!
        val one = people(listOf(NameLink("l", user, person, LinkKind.SAME))).person("maya1")
        assertEquals(mapOf("USD" to 3000L), one.netYouOweTotals)
        assertTrue(one.netTotals.isEmpty())
    }

    @Test
    fun theLinkAlwaysHangsTheTypedNameOnTheAccount() {
        val all = people()
        assertEquals("kofi" to "wilson", planCombine(all.person("kofi"), all.person("wilson")).link)
        assertEquals("kofi" to "wilson", planCombine(all.person("wilson"), all.person("kofi")).link)
    }

    @Test
    fun theSameGroupMergesTheOtherOneIntoThePageItStartedFrom() {
        val all = people()
        val plan = planCombine(all.person("maya1"), all.person("mayar"))
        assertEquals(listOf(MemberPair("flat", "mayar", "maya1")), plan.pairs)
        assertNull(plan.link)
        val one = people(combining = plan.pairs)
        assertEquals(mapOf("USD" to 7000L), one.person("maya1").netYouOweTotals)
        assertTrue(one.everyone.none { "mayar" in it.memberIds })
    }

    @Test
    fun linkedNamesComeAlongWhenOneOfThemIsMerged() {
        // Maya R. is linked to Lisbon's Maya, so merging her into Flat's Maya brings Lisbon with it.
        val links = listOf(NameLink("l", "maya2", "mayar", LinkKind.SAME))
        val all = people(links)
        val plan = planCombine(all.person("maya1"), all.person("mayar"))
        assertNull(plan.link)
        assertEquals(setOf("maya1", "maya2"), people(links, combining = plan.pairs).person("maya1").memberIds)
    }

    @Test
    fun someoneRemovedFromTheGroupIsNeverTheOneKept() {
        // Maya was removed and typed in again: her old bills still name the first one.
        val left = roster.filterNot { it.userId == "maya1" }
        val all = buildPeople(me, lines, left, emptyList())
        val plan = planCombine(all.person("maya1"), all.person("mayar"))
        assertEquals(listOf(MemberPair("flat", "maya1", "mayar")), plan.pairs)
    }

    @Test
    fun combiningSomeoneWithMeTakesEveryNameAndTheirMoney() {
        val links = listOf(NameLink("l", "maya2", "maya1", LinkKind.SAME))
        val plan = planCombineWithMe(people(links).person("maya1"), me)
        assertEquals(setOf(MemberPair("flat", "maya1", me), MemberPair("lisbon", "maya2", me)), plan.pairs.toSet())
        val after = people(links, combining = plan.pairs)
        assertEquals(setOf("mayar", "wilson"), (after.owing + after.youOwe).map { it.key }.toSet())
    }

    @Test
    fun aCombinedNameClaimedLaterStillCarriesItsLinks() {
        val links = listOf(NameLink("l", "maya2", "old", LinkKind.SAME))
        val one = people(links, claimedBy = mapOf("old" to "mayar", "mayar" to "maya1"))
        assertEquals(setOf("maya1", "maya2"), one.person("maya1").memberIds)
        assertEquals("a", followClaims(mapOf("b" to "a"))("b"))
        // Bad data must not hang the People tab.
        assertEquals("b", followClaims(mapOf("a" to "b", "b" to "a"))("a"))
    }

    @Test
    fun onlyBillsWithBothAreSplitAgain() {
        fun bill(
            group: String,
            vararg ids: String,
        ) = BillPeople(group, group + ids.joinToString(), "Bill", "2026-12-01", 1, ids.map { BillPerson(it, it, true, 1) })
        val plan = CombinePlan(listOf(MemberPair("flat", "mayar", "maya1")), null)
        val bills = listOf(bill("flat", "maya1", "mayar", me), bill("flat", "mayar", me), bill("lisbon", "maya1", "mayar"))
        assertEquals(1, billsWithBoth(plan, bills))
    }
}
