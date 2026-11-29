package app.splitevenly.ui.navigation

import app.splitevenly.ui.screen.home.makeGroupLabel
import kotlin.test.Test
import kotlin.test.assertEquals

class MakeGroupLabelsTest {
    @Test
    fun defaultNameReadsLikeTheMock() {
        assertEquals("One-time bills", defaultGroupName(emptyList()))
        assertEquals("Bob", defaultGroupName(listOf("Bob")))
        assertEquals("Bob & Tom", defaultGroupName(listOf("Bob", "Tom")))
        assertEquals("Ann, Bob & Tom", defaultGroupName(listOf("Ann", "Bob", "Tom")))
        assertEquals("Ann, Bob & 2 others", defaultGroupName(listOf("Ann", "Bob", "Cy", "Di")))
    }

    @Test
    fun menuLabelNamesUpToThree() {
        assertEquals("Make a group with Bob, Tom", makeGroupLabel(listOf("Bob", "Tom")))
        assertEquals("Make a group with Ann, Bob and 2 others", makeGroupLabel(listOf("Ann", "Bob", "Cy", "Di")))
    }
}
