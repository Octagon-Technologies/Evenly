package app.splitevenly.ui.navigation

import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class InviteCheckTest {
    private val calls = mutableListOf<String>()

    private suspend fun check(offline: Boolean = false, tapped: Boolean = true, vararg reads: () -> String?): InviteCheck {
        val answers = reads.iterator()
        return confirmInvite(
            offline = { offline },
            read = {
                calls += "read"
                answers.next()()
            },
            push = if (tapped) ({ calls += "push" }) else null,
        )
    }

    @Test
    fun offlineAnswersWithoutTouchingTheNetwork() = runTest {
        assertEquals(InviteCheck.Offline, check(offline = true))
        assertEquals(emptyList(), calls)
    }

    @Test
    fun aKnownInviteIsReadOnce() = runTest {
        assertEquals(InviteCheck.Confirmed("abc"), check(reads = arrayOf({ "abc" })))
        assertEquals(listOf("read"), calls)
    }

    @Test
    fun aGroupTheServerHasNotSeenIsPushedThenReadAgain() = runTest {
        assertEquals(InviteCheck.Confirmed("abc"), check(reads = arrayOf({ null }, { "abc" })))
        assertEquals(listOf("read", "push", "read"), calls)
    }

    @Test
    fun theQuietDisplayCheckNeverPushes() = runTest {
        assertEquals(InviteCheck.Failed, check(tapped = false, reads = arrayOf({ null })))
        assertEquals(listOf("read"), calls)
    }

    @Test
    fun aMissingBlankOrThrowingInviteIsAFailureTheUserIsTold() = runTest {
        assertEquals(InviteCheck.Failed, check(reads = arrayOf({ null }, { null })))
        assertEquals(InviteCheck.Failed, check(reads = arrayOf({ "" })))
        assertEquals(InviteCheck.Failed, check(reads = arrayOf({ error("timeout") })))
    }

    @Test
    fun leavingTheScreenIsNotReportedAsAFailure() = runTest {
        assertFailsWith<CancellationException> { check(reads = arrayOf({ throw CancellationException("left") })) }
    }
}
