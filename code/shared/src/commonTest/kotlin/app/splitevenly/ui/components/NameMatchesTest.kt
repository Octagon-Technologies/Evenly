package app.splitevenly.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NameMatchesTest {
    private val people = listOf(NameMatchUi("1", "Johnny"), NameMatchUi("2", "john"), NameMatchUi("3", "Wilson"))

    @Test
    fun exact_match_comes_first_ignoring_case_and_spaces() {
        assertEquals(listOf("2", "1"), matchingNames("  JOHN ", people).map { it.userId })
    }

    @Test
    fun nothing_typed_or_no_prefix_match_shows_nothing() {
        assertTrue(matchingNames("", people).isEmpty())
        assertTrue(matchingNames("son", people).isEmpty())
    }
}
