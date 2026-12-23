package app.splitevenly.ui.navigation

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.group.ClaimLine
import app.splitevenly.domain.group.ClaimPreview
import app.splitevenly.domain.group.Group
import app.splitevenly.domain.group.InvitePreview
import app.splitevenly.domain.group.UnclaimedName
import app.splitevenly.ui.screen.group.ClaimCard
import app.splitevenly.ui.screen.group.ClaimConfirmPersonUi
import app.splitevenly.ui.screen.group.IdentityAnswer
import app.splitevenly.ui.screen.group.shortEvidence
import app.splitevenly.ui.screen.group.toUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JoinRouteTest {
    private val group = Group(GroupId("g"), "Fall Break", "✈️", "USD", null, "invite", 1)
    private val steve = UnclaimedName(UserId("s"), "steve", 2, 6420, "USD", false)
    private val alex = UnclaimedName(UserId("a"), "Alex", 1, 1800, "USD", false)
    private val invite = InvitePreview(
        group.id, group.name, group.emoji, listOf("Bob", "Nina", "steve", "Alex"), listOf(steve, alex), false,
    )
    private val histories = mapOf(
        "s" to ClaimPreview("steve", listOf(ClaimLine("Dinner", 4100, "USD"), ClaimLine("Taxi", 2320, "USD")), emptyList(), 6420, "USD"),
        "a" to ClaimPreview("Alex", listOf(ClaimLine("Groceries", 1800, "USD")), emptyList(), 1800, "USD"),
    )
    private val offline = AppResult.Err(AppError.Network(AppError.Network.Kind.Offline))
    private var preview: AppResult<InvitePreview?> = AppResult.Ok(invite)
    private var history: (String) -> AppResult<ClaimPreview?> = { AppResult.Ok(histories[it]) }
    private var confirm: suspend () -> AppResult<Group> = { AppResult.Ok(group) }
    private val requests = mutableListOf<String>()
    private var receipt: JoinReceipt? = null
    private var submitted: IdentityAnswer? = null
    private val join = InviteJoin(
        previewInvite = { requests += "preview"; preview },
        inviteClaimPreview = { id, person ->
            assertEquals(group.id, id)
            requests += person.userId.value
            history(person.userId.value)
        },
        confirmInvite = { requests += "confirm"; confirm() },
        open = { result, answer ->
            requests += "open"
            receipt = result
            submitted = answer
        },
    )

    @Test
    fun nothingPickedShowsGuidanceAndShakesOnEachTapWithoutWriting() = runTest {
        join.load()
        assertEquals("Join Fall Break", join.state.label)
        repeat(2) { join.join() }
        assertEquals(2, join.state.shake)
        assertEquals("Pick your name, or choose \"No, I'm new here\".", join.state.error)
        assertEquals(listOf("preview"), requests)
        assertNull(submitted)
        join.toggle("s")
        assertNull(join.state.error)
    }

    @Test
    fun newIsExclusiveAndJoinsDirectlyWithOnlyTheNamesShownAnswered() = runTest {
        join.load()
        join.toggle("s")
        join.toggle(null)
        assertTrue(join.state.picked.isEmpty())
        join.toggle("a")
        assertFalse(join.state.newMember)
        join.toggle(null)
        assertEquals("Join as a new member", join.state.label)
        join.join()
        assertEquals(listOf("preview", "confirm", "open"), requests)
        assertEquals(IdentityAnswer(emptyList(), listOf("s", "a")), submitted)
        assertNull(join.state.confirmation)
        assertEquals("You joined Fall Break", receipt?.message)
        assertEquals(listOf("You", "Bob", "Nina", "Steve", "Alex"), receipt?.memberNames(false))
    }

    @Test
    fun oneNameReviewsMoneyAndGoBackWritesNothing() = runTest {
        join.load()
        assertEquals("2 expenses · $64.20 owed", shortEvidence(steve.toUi()))
        join.toggle("s")
        assertEquals("Join as Steve", join.state.label)
        join.join()
        val answer = assertNotNull(join.state.confirmation)
        assertEquals(listOf("Steve"), answer.claim.map { it.name })
        val card = ClaimCard(answer.claim)
        assertEquals("You're Steve?", card.title)
        assertEquals("This moves Steve's expenses to your account.", card.subtitle)
        assertFalse(card.showNames)
        assertEquals(listOf("$64.20"), card.totals)
        assertEquals(listOf("a"), answer.notMe)
        join.dismissSheet()
        join.confirm()
        assertEquals(listOf("preview", "s"), requests)
        assertNull(receipt)
        assertNull(submitted)
        assertEquals("Join as Steve", join.state.label)
        join.join()
        join.confirm()
        assertEquals(answer, submitted)
        assertEquals("You joined as Steve", receipt?.message)
        assertEquals(listOf("You", "Bob", "Nina", "Alex"), receipt?.memberNames(true))
        assertEquals(invite.memberNames.size + 1, receipt?.memberNames(false)?.size)
    }

    @Test
    fun twoNamesShareOneTotalAndOnlyYesCommits() = runTest {
        join.load()
        join.toggle("s")
        join.toggle("a")
        assertEquals("Join as Steve and Alex", join.state.label)
        join.join()
        val people = assertNotNull(join.state.confirmation).claim
        assertEquals(listOf("Steve", "Alex"), people.map { it.name })
        val card = ClaimCard(people)
        assertEquals("You're Steve and Alex?", card.title)
        assertEquals("These expenses move to your account.", card.subtitle)
        assertTrue(card.showNames)
        assertEquals(listOf("$82.20"), card.totals)
        assertEquals(listOf("preview", "s", "a"), requests)
        join.confirm()
        assertEquals(listOf("preview", "s", "a", "confirm", "open"), requests)
        assertEquals(IdentityAnswer(people, emptyList()), submitted)
        assertEquals("You joined as Steve and Alex", receipt?.message)
        assertEquals(listOf("You", "Bob", "Nina"), receipt?.memberNames(true))
    }

    @Test
    fun offlineReviewAndConfirmationKeepTheSelectionWithoutSubmitting() = runTest {
        join.load()
        join.toggle("s")
        history = { offline }
        join.join()
        assertEquals(listOf("preview", "s"), requests)
        assertEquals("You're offline. Connect, then tap Join again.", join.state.error)
        history = { AppResult.Ok(histories[it]) }
        join.join()
        confirm = { offline }
        join.confirm()
        assertNull(receipt)
        assertNull(submitted)
        assertNull(join.state.confirmation)
        assertEquals("Join as Steve", join.state.label)
        assertEquals("You're offline. Connect, then tap Join again.", join.state.error)
    }

    @Test
    fun offlineOpeningRetriesThePreviewOnly() = runTest {
        preview = offline
        join.load()
        assertFalse(join.state.expired)
        assertEquals("You're offline. Connect, then tap Join again.", join.state.error)
        preview = AppResult.Ok(invite)
        join.join()
        assertEquals(invite, join.state.preview)
        assertEquals(listOf("preview", "preview"), requests)
    }

    @Test
    fun invalidLinkCannotBeSubmitted() = runTest {
        preview = AppResult.Ok(null)
        join.load()
        join.toggle(null)
        join.join()
        assertTrue(join.state.expired)
        assertEquals(listOf("preview"), requests)
    }

    @Test
    fun rotationAtConfirmShowsExpiryInsteadOfJoiningLocally() = runTest {
        confirm = { AppResult.Err(AppError.Backend(null, "GROUP_NOT_FOUND", null)) }
        join.load()
        join.toggle(null)
        join.join()
        assertTrue(join.state.expired)
        assertNull(receipt)
        assertNull(submitted)
    }

    @Test
    fun staleNameRefreshesTheListWithoutAcceptingAPartialClaim() = runTest {
        join.load()
        join.toggle("s")
        join.toggle("a")
        history = { if (it == "a") AppResult.Ok(null) else AppResult.Ok(histories[it]) }
        preview = AppResult.Ok(invite.copy(candidates = listOf(steve)))
        join.join()
        assertEquals(listOf("preview", "s", "a", "preview"), requests)
        assertNull(join.state.confirmation)
        assertTrue(join.state.picked.isEmpty())
        assertNotNull(join.state.error)
        assertNull(submitted)
    }

    @Test
    fun alreadyActiveOpensWithoutWritingOrAddingAnotherMember() = runTest {
        preview = AppResult.Ok(invite.copy(alreadyMember = true))
        join.load()
        assertEquals(listOf("preview", "open"), requests)
        assertEquals(invite.memberNames.size, receipt?.memberNames(false)?.size)
        assertNull(receipt?.message)
        assertNull(submitted)
    }

    @Test
    fun repeatedTapsDuringConfirmationCannotCreateAnotherJoin() = runTest {
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<AppResult<Group>>()
        confirm = { started.complete(Unit); response.await() }
        join.load()
        join.toggle("s")
        join.join()
        val submit = launch { join.confirm() }
        started.await()
        assertEquals("Joining…", join.state.label)
        join.confirm()
        join.toggle(null)
        join.join()
        assertNull(submitted)
        response.complete(AppResult.Ok(group))
        submit.join()
        assertEquals(listOf("preview", "s", "confirm", "open"), requests)
        assertEquals("You joined as Steve", receipt?.message)
    }

    @Test
    fun mixedCurrenciesStaySeparateAndPayerHistoryIsNeverAddedToDebt() {
        val paid = listOf(ClaimLine("Dinner", 24000, "USD"))
        val cad = ClaimPreview("Alex", listOf(ClaimLine("Lunch", 2200, "CAD")), paid, 2200, null)
        val people = listOf(ClaimConfirmPersonUi("s", histories.getValue("s")), ClaimConfirmPersonUi("a", cad))
        assertEquals(listOf("USD 64.20", "CAD 22.00"), ClaimCard(people).totals)
    }
}
