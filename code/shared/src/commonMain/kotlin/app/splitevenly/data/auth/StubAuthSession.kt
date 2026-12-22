package app.splitevenly.data.auth

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.UserDao
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.domain.auth.AccountStatus
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.auth.OAuthProvider
import app.splitevenly.domain.auth.SignOutOutcome
import app.splitevenly.newId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Local-only [AuthSession] for the MVP. "Signing in" with any provider creates (or reloads) a single
 * local account keyed by a fixed email, so groups/expenses created under it persist across launches.
 * No network — real Supabase auth replaces this impl behind the same interface (06 §5.5).
 */
@OptIn(ExperimentalTime::class)
class StubAuthSession(
    private val userDao: UserDao,
    private val clock: Clock = Clock.System,
) : AuthSession {
    private val _currentUserId = MutableStateFlow<UserId?>(null)
    override val currentUserId: StateFlow<UserId?> = _currentUserId.asStateFlow()

    private val suggestion = MutableStateFlow<String?>(null)
    override val suggestedProfileName = suggestion.asStateFlow()

    override suspend fun signIn(displayName: String): UserId {
        val existing = userDao.findByEmail(STUB_EMAIL)
        val id =
            existing?.id ?: run {
                val now = clock.nowEpochMillis()
                val user =
                    UserEntity(
                        id = newId(),
                        displayName = displayName.ifBlank { "You" },
                        email = STUB_EMAIL,
                        baseCurrency = "USD",
                        createdAt = now,
                        updatedAt = now,
                    )
                userDao.upsert(user)
                user.id
            }
        return UserId(id).also { _currentUserId.value = it }
    }

    // No network in the stub: every provider / OTP path resolves to the same single local account,
    // so the offline-first build stays fully usable without Supabase configured.
    override suspend fun signInWithProvider(provider: OAuthProvider): AppResult<Unit> {
        signIn("You")
        return AppResult.Ok(Unit)
    }

    // Mirrors signInWithProvider: no network in the stub, so the native ID token/nonce/authorization
    // code are unused. Apple’s name is only a suggestion until the person saves their profile.
    override suspend fun signInWithAppleIdToken(
        idToken: String,
        rawNonce: String,
        fullName: String?,
        authorizationCode: String?,
    ): AppResult<Unit> {
        suggestion.value = fullName
        signIn("You")
        return AppResult.Ok(Unit)
    }

    override suspend fun sendEmailOtp(email: String): AppResult<Unit> = AppResult.Ok(Unit)

    override suspend fun verifyEmailOtp(
        email: String,
        token: String,
    ): AppResult<UserId> = AppResult.Ok(signIn("You"))

    override suspend fun signInWithPassword(
        email: String,
        password: String,
    ): AppResult<UserId> = AppResult.Ok(signIn(email.substringBefore('@').replaceFirstChar { it.uppercase() }))

    override suspend fun accountStatus(): AppResult<AccountStatus> {
        val name = userDao.findByEmail(STUB_EMAIL)?.displayName
        return AppResult.Ok(AccountStatus(needsOnboarding = !hasCompletedProfile(name)))
    }

    // No server and no second account: the stub's single local account IS the local data, so there is
    // nothing to push and nothing to leak into a next signed-in user. Wiping here would just destroy
    // the offline build's only copy of the user's expenses.
    override suspend fun signOut(discardUnsynced: Boolean): SignOutOutcome {
        suggestion.value = null
        _currentUserId.value = null
        return SignOutOutcome.SignedOut
    }

    override suspend fun requestAccountDeletion(): AppResult<Long> {
        // No server, and no other device/account to preserve a grace period for: drop the local row and
        // sign out immediately, same as the old deleteAccount behavior. Real (Supabase-backed) accounts
        // go through the 30-day request/cancel flow instead — see SupabaseAuthSession.
        userDao.findByEmail(STUB_EMAIL)?.let { userDao.delete(it.id) }
        suggestion.value = null
        _currentUserId.value = null
        return AppResult.Ok(clock.nowEpochMillis())
    }

    override suspend fun cancelAccountDeletion(): AppResult<Unit> = AppResult.Ok(Unit)

    override suspend fun pendingDeletionAt(): AppResult<Long?> = AppResult.Ok(null)

    private companion object {
        const val STUB_EMAIL = "you@evenly.local"
    }
}
