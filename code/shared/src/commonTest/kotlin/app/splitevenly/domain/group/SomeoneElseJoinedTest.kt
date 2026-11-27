package app.splitevenly.domain.group

import app.splitevenly.core.id.UserId
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [someoneElseJoined] decides when a group's invite card goes away (feedback-round-nov-2026.md, W6). */
class SomeoneElseJoinedTest {
    private val me = UserId("me")

    private fun member(
        id: String,
        placeholder: Boolean = false,
        joinedByLink: Boolean = false,
    ) = Member(UserId(id), id, isPlaceholder = placeholder, isAdmin = false, joinedAt = 0L, joinedByLink = joinedByLink)

    @Test
    fun aNewGroupWithOnlyMeHasNoJoiner() {
        assertFalse(listOf(member("me")).someoneElseJoined(me))
    }

    @Test
    fun handTypedNamesDoNotCount() {
        val roster = listOf(member("me"), member("bob", placeholder = true), member("tom", placeholder = true))
        assertFalse(roster.someoneElseJoined(me))
    }

    @Test
    fun anotherAccountJoiningCounts() {
        assertTrue(listOf(member("me"), member("ana")).someoneElseJoined(me))
    }

    @Test
    fun aWebGuestWhoNamedThemselvesFromTheLinkCounts() {
        val roster = listOf(member("me"), member("guest", placeholder = true, joinedByLink = true))
        assertTrue(roster.someoneElseJoined(me))
    }

    @Test
    fun iDoNotCountEvenWhenTheRosterHasOnlyRealAccounts() {
        // Before auth resolves the viewer is unknown; any real member then reads as "someone else", which
        // only hides the card. The other direction (showing it in a joined group) is what must not happen.
        assertFalse(listOf(member("me")).someoneElseJoined(me))
        assertTrue(listOf(member("me")).someoneElseJoined(null))
    }
}
