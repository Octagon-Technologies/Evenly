package app.splitevenly.data.auth

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.data.db.dao.UserDao
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.domain.auth.AccountStatus
import app.splitevenly.domain.auth.OAuthProvider
import app.splitevenly.ui.navigation.AccountDestination
import app.splitevenly.ui.navigation.destination
import app.splitevenly.ui.screen.auth.MagicLinkState
import app.splitevenly.ui.screen.auth.editedEmailOtp
import app.splitevenly.ui.screen.auth.otpBoxText
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountStatusTest {
    @Test
    fun profileSentinelRemainsIncomplete() {
        listOf(null, "", " ", " You ").forEach { assertFalse(hasCompletedProfile(it)) }
        assertTrue(hasCompletedProfile("Sam"))
    }

    @Test
    fun confirmedNewAccountRequiresOnboarding() {
        val new = AppResult.Ok(AccountStatus(needsOnboarding = true))
        assertEquals(new, resolveAccountStatus(null, new))
        assertEquals(new, resolveAccountStatus("You", new))
    }

    @Test
    fun returningAccountOnFreshInstallSkipsOnboarding() {
        val existing = AppResult.Ok(AccountStatus(needsOnboarding = false))
        assertEquals(existing, resolveAccountStatus(null, existing))
    }

    @Test
    fun failedFirstProfileLookupRemainsRetryable() {
        val failure = AppResult.Err(AppError.Network(AppError.Network.Kind.Offline))
        assertEquals(failure, resolveAccountStatus(null, failure))
        assertEquals(failure, resolveAccountStatus("You", failure))
    }

    @Test
    fun completedLocalProfileIsPreservedOfflineOrBeforeItsFirstPush() {
        val existing = AppResult.Ok(AccountStatus(needsOnboarding = false))
        val failure = AppResult.Err(AppError.Network(AppError.Network.Kind.Offline))
        val new = AppResult.Ok(AccountStatus(needsOnboarding = true))
        assertEquals(existing, resolveAccountStatus("Sam", failure))
        assertEquals(existing, resolveAccountStatus("Sam", new))
    }

    @Test
    fun deletionGateSurvivesLocalProfileResolution() {
        val pending = AppResult.Ok(AccountStatus(needsOnboarding = false, pendingDeletionAt = 123L))
        assertEquals(pending, resolveAccountStatus("Sam", pending))
    }

    @Test
    fun emailAndProvidersShareTheAccountDecision() = runTest {
        val paths = listOf<suspend (StubAuthSession) -> Unit>(
            { it.verifyEmailOtp("sam@example.com", "482913") },
            { it.signInWithProvider(OAuthProvider.GOOGLE) },
            { it.signInWithProvider(OAuthProvider.APPLE) },
            { it.signInWithAppleIdToken("token", "nonce", "Sam", null) },
        )
        for (signIn in paths) {
            val users = ProfileStore()
            val auth = StubAuthSession(users)
            signIn(auth)
            assertEquals("You", users.profile?.displayName)
            assertEquals(AccountDestination.Setup, auth.accountStatus().destination())

            // A provider suggestion is never evidence of completion when the server is unavailable.
            val unknown = AppResult.Err(AppError.Network(AppError.Network.Kind.Offline))
            assertEquals(AccountDestination.Retry, resolveAccountStatus(users.profile?.displayName, unknown).destination())
            val pending = AppResult.Ok(AccountStatus(needsOnboarding = true, pendingDeletionAt = 123L))
            assertEquals(AccountDestination.PendingDeletion, resolveAccountStatus(users.profile?.displayName, pending).destination())

            users.profile = users.profile!!.copy(displayName = "Sam")
            auth.signOut()
            assertNull(auth.suggestedProfileName.value)
            signIn(auth)
            assertEquals(AccountDestination.Home, auth.accountStatus().destination())
            assertEquals(AccountDestination.PendingDeletion, resolveAccountStatus(users.profile?.displayName, pending).destination())
        }
    }

    @Test
    fun appleNameIsAvailableAtAdmissionWithoutCompletingSetup() = runTest {
        val auth = StubAuthSession(ProfileStore())
        auth.signInWithAppleIdToken("token", "nonce", "Sam", null)
        assertEquals("Sam", auth.suggestedProfileName.value)
        assertEquals(AccountDestination.Setup, auth.accountStatus().destination())
    }

    @Test
    fun rejectedCodeIsReplacedEvenWhenTheKeyboardAppendsOrDeletes() {
        assertEquals("4", editedEmailOtp("123456", "1234564", wrong = true))
        assertEquals("1", editedEmailOtp("123456", "1", wrong = true))
        assertEquals("", editedEmailOtp("123456", "12345", wrong = true))
        assertEquals("482913", editedEmailOtp("123456", "482 913", wrong = true))
        assertEquals("12345678", editedEmailOtp("123456", "12345678", wrong = false))
    }

    @Test
    fun sixBoxesDisplayEveryDigitAcceptedByTheParser() {
        for (length in 0..8) {
            val code = "12345678".take(length)
            assertEquals(code, (0..5).joinToString("") { otpBoxText(code, it) })
        }
    }

    @Test
    fun verifyAndResendShareOneBusyGuard() {
        assertEquals(
            setOf(MagicLinkState.Sent, MagicLinkState.WrongCode, MagicLinkState.Resent),
            MagicLinkState.entries.filter { it.acceptsCode }.toSet(),
        )
    }
}

/** Only the profile operations used by the offline auth implementation. */
private class ProfileStore : UserDao {
    var profile: UserEntity? = null

    override suspend fun upsert(user: UserEntity) { profile = user }
    override suspend fun findByEmail(email: String) = profile?.takeIf { it.email == email }
    override suspend fun getById(id: String) = profile?.takeIf { it.id == id }
    override suspend fun upsertAll(users: List<UserEntity>) = error("unused")
    override suspend fun upsertMember(member: MemberEntity) = error("unused")
    override suspend fun delete(id: String) = error("unused")
    override suspend fun allForSync() = error("unused")
    override fun observeById(id: String) = error("unused")
    override suspend fun updatePaymentHandles(
        id: String, venmo: String?, cashapp: String?, paypal: String?, zelle: String?, now: Long,
    ) = error("unused")
    override suspend fun updatePreferredPaymentApp(id: String, app: String?, now: Long) = error("unused")
    override suspend fun updateProfile(id: String, name: String, currency: String, now: Long) = error("unused")
    override suspend fun updateBaseCurrency(id: String, currency: String, now: Long) = error("unused")
    override suspend fun updateDisplayName(id: String, name: String, now: Long) = error("unused")
    override suspend fun updateNotificationPrefs(
        id: String, newExpenses: Boolean, payments: Boolean, conflictReminders: Boolean, now: Long,
    ) = error("unused")
    override suspend fun updateThemeMode(id: String, mode: String, now: Long) = error("unused")
    override fun observePlaceholdersInGroup(groupId: String) = error("unused")
    override suspend fun countPlaceholderName(groupId: String, name: String) = error("unused")
}
