package app.splitevenly.ui.screen.people

import app.splitevenly.domain.people.Person
import kotlin.test.Test
import kotlin.test.assertEquals

class CombineNoteTest {
    private fun person(name: String) =
        Person(name, name, false, setOf(name), emptySet(), emptyList(), emptyList(), emptyList(), emptyList())

    private fun note(
        groups: List<String?>,
        bills: Int = 0,
        withMe: Boolean = false,
    ) = combineNote(CombineConfirmUi(person("maya"), if (withMe) null else person("mya"), null, groups, bills))

    @Test
    fun saysWhoSeesItAndWhetherItCanBeUndone() {
        assertEquals("Only you see this. You can unlink them later.", note(emptyList()))
        assertEquals("Everyone in Flat bills will see this, and it can't be undone later.", note(listOf("Flat bills")))
        assertEquals("Everyone on the bill will see this, and it can't be undone later.", note(listOf(null)))
        assertEquals("Everyone in those groups will see this, and it can't be undone later.", note(listOf("Flat bills", null)))
    }

    @Test
    fun saysWhichBillsAreSplitAgain() {
        assertEquals(
            "They're both on 1 bill, so it will be split again. Everyone on the bill will see this, and it can't be undone later.",
            note(listOf(null), bills = 1),
        )
        assertEquals(
            "You and Maya are both on 2 bills, so those will be split again. Everyone in Lisbon will see this, and it can't be undone later.",
            note(listOf("Lisbon"), bills = 2, withMe = true),
        )
    }
}
