package app.splitevenly.data.auth

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.asErr
import app.splitevenly.core.error.asOk
import app.splitevenly.core.id.UserId
import app.splitevenly.core.log.Log
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.SignOutWipeDao
import app.splitevenly.data.db.dao.UserDao
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.remote.supabase.PushController
import app.splitevenly.data.remote.supabase.SupabaseConfig
import app.splitevenly.data.remote.supabase.SyncEngine
import app.splitevenly.data.remote.supabase.SyncManager
import app.splitevenly.domain.auth.AccountStatus
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.auth.CacheIssue
import app.splitevenly.domain.auth.OAuthProvider
import app.splitevenly.domain.auth.REVIEW_DEMO_EMAIL
import app.splitevenly.domain.auth.SaveBlocker
import app.splitevenly.domain.auth.SignOutOutcome
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.AppForeground
import app.splitevenly.platform.EvAnalytics
import app.splitevenly.platform.SecureStorage
import app.splitevenly.platform.isDebugBuild
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.Apple
import io.github.jan.supabase.auth.providers.Facebook
import io.github.jan.supabase.auth.providers.Google
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.providers.builtin.IDToken
import io.github.jan.supabase.auth.providers.builtin.OTP
import io.github.jan.supabase.auth.status.SessionSource
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Real [AuthSession] over Supabase Auth (06 §5.5). Supports the three providers the sign-in screen
 * offers — **Google / Apple** (browser OAuth via the `splitevenly://login-callback` redirect) and
 * **Email** (six-digit code) — plus an anonymous fallback for the offline-first path.
 *
 * Provider/OTP sessions arrive asynchronously (browser redirect or email tap → [SupabaseClient]
 * handles the deep link → `sessionStatus` flips), so [mirrorCurrentUser] runs off the session-status
 * stream: whenever a session exists it mirrors the server `users` row into Room (preserving any local
 * profile edits) and updates [currentUserId]. Each provider call only *launches* the flow.
 */
@OptIn(ExperimentalTime::class)
class SupabaseAuthSession(
    private val client: SupabaseClient,
    private val userDao: UserDao,
    private val syncEngine: SyncEngine? = null,
    private val syncManager: SyncManager? = null,
    private val pushController: PushController? = null,
    private val appForeground: AppForeground? = null,
    private val clock: Clock = Clock.System,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val analytics: EvAnalytics? = null,
    // Calls the apple-link-token / apple-revoke-token edge functions (Apple Sign In native plan §5 P4).
    // Optional-ctor-dep: unwired (tests) just skips both calls, same as no [analytics].
    private val httpClient: HttpClient? = null,
    // Sign-out's cache wipe (#24). Optional-ctor-dep like the rest: a test that passes nothing gets
    // the old sign-out behaviour rather than a null-pointer, and production DI always wires it.
    private val signOutWipeDao: SignOutWipeDao? = null,
    // Holds the web bill-link plaintext tokens, which are per-session bearer credentials.
    private val secureStorage: SecureStorage? = null,
) : AuthSession {
    private val accountLock = Mutex()
    // The first mirror already read the live profile on a fresh install. Consume its account
    // decision at the navigation gate, rather than reading those same columns a second time.
    private var initialAccountStatus: Pair<String, AppResult<AccountStatus>>? = null
    private var mirroredEmail: String? = null
    // The account this launch opened from the device, before the server vouched for its session.
    @Volatile
    private var savedUserId: String? = null
    private val _currentUserId = MutableStateFlow<UserId?>(null)
    override val currentUserId: StateFlow<UserId?> = _currentUserId.asStateFlow()
    private val _suggestedProfileName = MutableStateFlow<String?>(null)
    override val suggestedProfileName = _suggestedProfileName.asStateFlow()
    private val _admittingAccount = MutableStateFlow(false)
    override val admittingAccount = _admittingAccount.asStateFlow()
    private val _cacheIssue = MutableStateFlow<CacheIssue?>(null)
    override val cacheIssue = _cacheIssue.asStateFlow()

    // Before the status collector below, so a launch never publishes "signed out" while a saved login is
    // still being refreshed.
    private val savedAdmission = scope.launch { accountLock.withLock { admitSavedAccount() } }

    // Who the server currently vouches for. Network loops follow this rather than [currentUserId], which
    // outlives an expired token: without a session PostgREST answers as anon, and starting the loops when
    // the session lands is also what sends offline edits up straight away.
    private val sessionUserId: StateFlow<UserId?> =
        combine(_currentUserId, client.auth.sessionStatus) { owner, status ->
            owner?.takeIf { (status as? SessionStatus.Authenticated)?.session?.user?.id == it.value }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    init {
        // A token can change while an old sync is queued. Check both identities under
        // the sync lock, including background delivery and startup.
        syncEngine?.bindSession { id ->
            _currentUserId.value?.value == id && client.auth.currentUserOrNull()?.id == id
        }
        scope.launch {
            savedAdmission.join()
            client.auth.sessionStatus.collect { accountLock.withLock { mirrorCurrentUser() } }
        }
        // No loop runs without a session, so nothing else would tell an empty list to stop loading.
        scope.launch {
            savedAdmission.join()
            client.auth.sessionStatus.collectLatest { status ->
                if (status is SessionStatus.Authenticated || status is SessionStatus.NotAuthenticated) return@collectLatest
                if (status is SessionStatus.Initializing) delay(SESSION_WAIT_MS)
                _currentUserId.value?.let {
                    syncEngine?.hydration?.pullFinished(it.value, AppError.Network(AppError.Network.Kind.Offline).asErr())
                }
            }
        }
        // Live sync (F7): prompt push-on-write + Realtime doorbell pull + a periodic safety net,
        // replacing the old fixed 15s heartbeat. Gated on the app being visible so a backgrounded
        // device holds no socket and runs no loops; with no AppForeground wired (tests) it runs
        // ungated, as before. Falls back to nothing extra when no SyncManager is wired (tests).
        syncManager?.bind(scope, sessionUserId, appForeground?.state ?: flowOf(true))
        // Push (F7): register the FCM token for the signed-in user + pull on delivered messages.
        pushController?.bind(scope, sessionUserId)
    }

    // supabase-kt loads the stored session asynchronously (sessionStatus starts at Initializing), and
    // currentUserId only flips once mirrorCurrentUser has run. Bounded so a stuck restore falls back to
    // sign-in, whose own currentUserId watcher still forwards to Home if the session lands later.
    override suspend fun awaitRestoredSession(): UserId? =
        withTimeoutOrNull(RESTORE_TIMEOUT_MS) {
            savedAdmission.join()
            currentUserId.value?.let { return@withTimeoutOrNull it }
            client.auth.sessionStatus.first { it !is SessionStatus.Initializing }
            if (client.auth.currentUserOrNull() == null) null else currentUserId.first { it != null }
        } ?: currentUserId.value

    override suspend fun signIn(displayName: String): UserId = accountLock.withLock {
        if (client.auth.currentUserOrNull() == null) {
            client.auth.signInAnonymously()
        }
        val user = client.auth.currentUserOrNull() ?: error("Supabase sign-in returned no session")
        check(mirrorCurrentUser(seedName = displayName.ifBlank { PLACEHOLDER_NAME }) == user.id)
        UserId(user.id)
    }

    override suspend fun signInWithProvider(provider: OAuthProvider): AppResult<Unit> =
        runCatching {
            _cacheIssue.value = null
            when (provider) {
                OAuthProvider.GOOGLE -> client.auth.signInWith(Google)
                OAuthProvider.APPLE -> client.auth.signInWith(Apple)
                OAuthProvider.FACEBOOK -> client.auth.signInWith(Facebook)
            }
            AppResult.Ok(Unit)
        }.getOrElse { AppError.Unexpected(it).asErr() }

    override suspend fun signInWithAppleIdToken(
        idToken: String,
        rawNonce: String,
        fullName: String?,
        authorizationCode: String?,
    ): AppResult<Unit> =
        runCatching {
            _cacheIssue.value = null
            // Apple supplies the name only on first authorization, outside the token. The
            // session collector must not publish an id before we have saved that suggestion.
            accountLock.withLock {
                client.auth.signInWith(IDToken) {
                    this.idToken = idToken
                    this.provider = Apple
                    this.nonce = rawNonce
                }
                if (mirrorCurrentUser(fallbackName = fullName) == null) return AppError.SessionExpired.asErr()
                // Capture this session's credentials before releasing the lock. The best-effort
                // grant exchange must outlive navigation away from the sign-in screen.
                if (authorizationCode != null) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { linkAppleToken(authorizationCode) }
                }
            }
            AppResult.Ok(Unit)
        }.getOrElse { AppError.Unexpected(it).asErr() }

    private suspend fun linkAppleToken(authorizationCode: String) {
        runCatching { callAppleEdgeFunction("apple-link-token", Json.encodeToString(LinkAppleTokenReq(authorizationCode))) }
    }

    /**
     * POSTs to an `apple-link-token`/`apple-revoke-token` edge function as the signed-in user (same
     * Bearer-user-token + anon-apikey shape as [app.splitevenly.data.remote.supabase.ReceiptOcrHttp]).
     * No [httpClient] wired or no live session both silently skip the call — both functions are already
     * best-effort on the server side too (Guideline 5.1.1(v) revocation must never block sign-in or
     * account deletion).
     */
    private suspend fun callAppleEdgeFunction(
        function: String,
        body: String,
    ) {
        val http = httpClient ?: return
        val token = client.auth.currentSessionOrNull()?.accessToken ?: return
        http.post("${SupabaseConfig.URL}/functions/v1/$function") {
            header("Authorization", "Bearer $token")
            header("apikey", SupabaseConfig.ANON_KEY)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

    override suspend fun sendEmailOtp(email: String): AppResult<Unit> {
        _cacheIssue.value = null
        val trimmed = email.trim()
        val started = TimeSource.Monotonic.markNow()
        return try {
            if (isDebugBuild() && trimmed.lowercase().endsWith(DEBUG_TEST_EMAIL_DOMAIN)) {
                relayDebugOtp(trimmed)
            } else {
                client.auth.signInWith(OTP) { this.email = trimmed }
                AppResult.Ok(Unit)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            emailSendError(failure).also { Log.d("Auth email send failed: ${it.logLabel()}") }.asErr()
        } finally {
            Log.d("Auth email send: ${started.elapsedNow().inWholeMilliseconds}ms")
        }
    }

    /**
     * Debug builds only: `@sharecost.test` personas have no real inbox, so the `debug-otp-relay` edge
     * function mints the same OTP Supabase would have sent and mails it to the owner instead.
     * Verification still goes through [verifyEmailOtp], so the rest of sign-in is the production path.
     */
    private suspend fun relayDebugOtp(email: String): AppResult<Unit> {
        val http = httpClient ?: return AppError.NotAuthorized.asErr()
        val res =
            http.post("${SupabaseConfig.URL}/functions/v1/debug-otp-relay") {
                header("Authorization", "Bearer ${SupabaseConfig.ANON_KEY}")
                header("apikey", SupabaseConfig.ANON_KEY)
                contentType(ContentType.Application.Json)
                setBody(Json.encodeToString(DebugOtpReq(email)))
            }
        return when (res.status.value) {
            in 200..299 -> AppResult.Ok(Unit)
            429 -> AppError.Backend(status = 429, code = "over_email_send_rate_limit", detail = null).asErr()
            else -> AppError.Backend(status = res.status.value, code = "debug_otp_relay", detail = null).asErr()
        }
    }

    override suspend fun verifyEmailOtp(
        email: String,
        token: String,
    ): AppResult<UserId> =
        try {
            _cacheIssue.value = null
            val started = TimeSource.Monotonic.markNow()
            client.auth.verifyEmailOtp(type = OtpType.Email.EMAIL, email = email.trim(), token = token.trim())
            Log.d("Auth OTP exchange: ${started.elapsedNow().inWholeMilliseconds}ms")
            val user = client.auth.currentUserOrNull() ?: return AppError.SessionExpired.asErr()
            if (accountLock.withLock { mirrorCurrentUser() } != user.id) return AppError.SessionExpired.asErr()
            AppResult.Ok(UserId(user.id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: AuthRestException) {
            AppError.Backend(status = failure.statusCode, code = failure.error, detail = null).asErr()
        } catch (failure: Exception) {
            AppError.Unexpected(failure).asErr()
        }

    override suspend fun signInWithPassword(
        email: String,
        password: String,
    ): AppResult<UserId> {
        val isReviewDemo = email.trim().equals(REVIEW_DEMO_EMAIL, ignoreCase = true)
        if (!isDebugBuild() && !isReviewDemo) return AppError.NotAuthorized.asErr()
        return signInWithPasswordUnguarded(email, password)
    }

    private suspend fun signInWithPasswordUnguarded(
        email: String,
        password: String,
    ): AppResult<UserId> =
        runCatching {
            _cacheIssue.value = null
            client.auth.signInWith(Email) {
                this.email = email.trim()
                this.password = password
            }
            val user = client.auth.currentUserOrNull() ?: return AppError.SessionExpired.asErr()
            if (accountLock.withLock { mirrorCurrentUser() } != user.id) return AppError.SessionExpired.asErr()
            AppResult.Ok(UserId(user.id))
        }.getOrElse { AppError.Unexpected(it).asErr() }

    // App's debug launch path asks for a start destination before the NavHost mounts.
    // Leave its result (including an error) for the same gate that handles all other paths.
    override suspend fun hasOnboardedProfile(): Boolean = accountLock.withLock {
        val uid = _currentUserId.value?.value ?: return@withLock false
        val result = accountStatusLocked()
        initialAccountStatus = uid to result
        (result as? AppResult.Ok)?.value?.needsOnboarding == false
    }

    override suspend fun accountStatus(): AppResult<AccountStatus> {
        // Outside the lock: the refresh this waits for is published through it.
        if (savedAccountStatus() != null) {
            client.auth.sessionStatus.first { it is SessionStatus.Authenticated || it is SessionStatus.NotAuthenticated }
        }
        return accountLock.withLock { accountStatusLocked() }
    }

    override fun savedAccountStatus(): AccountStatus? =
        savedUserId?.takeIf { it == _currentUserId.value?.value }?.let { AccountStatus(needsOnboarding = false) }

    private suspend fun accountStatusLocked(): AppResult<AccountStatus> {
        val uid = _currentUserId.value?.value ?: return AppError.SessionExpired.asErr()
        val user = client.auth.currentUserOrNull()?.takeIf { it.id == uid } ?: return AppError.SessionExpired.asErr()
        initialAccountStatus?.takeIf { it.first == uid }?.let {
            initialAccountStatus = null
            return it.second
        }
        val start = TimeSource.Monotonic.markNow()
        var localName: String? = null
        val result = try {
            val local = userDao.getById(uid)
            localName = local?.displayName
            if (local == null) {
                // Retry after a failed mirror. Setup needs a real row to update.
                loadMissingProfile(user, seedName = null)
            } else {
                val row = client.from("users")
                    .select(Columns.list("display_name", "deletion_requested_at")) { filter { eq("id", uid) } }
                    .decodeList<AccountProfileRow>().singleOrNull()
                resolveAccountStatus(localName, profileStatus(row?.displayName, row?.deletionRequestedAt).asOk())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            resolveAccountStatus(localName, AppError.Unexpected(failure).asErr())
        }
        Log.d("Auth profile decision: ${start.elapsedNow().inWholeMilliseconds}ms")
        return if (client.auth.currentUserOrNull()?.id == uid) result else AppError.SessionExpired.asErr()
    }

    /**
     * Sign out and clear this device's cache of the account that just left (#24).
     *
     * This used to be four lines that touched Room not at all, so signing in as someone else on the
     * same device left account A's rows in place and the next [SyncEngine.push] sent them up under
     * account B's session.
     *
     * The order below is the whole design, and each step is load-bearing:
     *
     * 1. **Push first.** Local writes that never reached the server are real user data; wiping them is
     *    a silent loss (`data/AGENTS.md` Rule 1).
     * 2. **Then ask the cache, not the push, whether anything is still pending.** `push()` returning
     *    `Ok` is *not* "everything reached the server": #8's in-flight-edit guard deliberately leaves an
     *    expense dirty when a local edit lands during the round trip, and that path throws nothing, so
     *    the push reports success with a local-only expense still sitting there. The count is the only
     *    honest question, so it is asked on every sign-out rather than only after a failed push — and
     *    when the count itself throws it fails **closed** (`UnsyncedChanges(null)`), because a failing
     *    DB read is not evidence that there is nothing to lose.
     * 3. **The count and the wipe run inside the sync fence, as one unit.** Closing the fence refuses
     *    every push and pull for this account *including the ones already queued*, and holding the sync
     *    lock across both means nothing can dirty a row between counting and wiping, and nothing can
     *    re-land the account's rows into the cache we just emptied. Nulling `currentUserId` only stops
     *    `SyncManager`'s loops; other launches can outlive those loops. See [SyncGate].
     * 4. **Unregister the push token, then sign out of Supabase.** Both need A's session to still
     *    authenticate, so `client.auth.signOut()` stays last.
     *
     * Deliberately NOT reused by [requestAccountDeletion]: a deletion is cancellable within its grace
     * period, so its local state has to survive (Rule 9), and its failure branch must wipe nothing.
     */
    override suspend fun signOut(discardUnsynced: Boolean): SignOutOutcome =
        accountLock.withLock { signOutLocked(discardUnsynced) }

    private suspend fun signOutLocked(discardUnsynced: Boolean): SignOutOutcome {
        val userId = _currentUserId.value?.value
        val engine = syncEngine
        if (userId != null && engine != null) {
            val pushed = if (discardUnsynced) null else engine.push(userId)
            val question = try {
                engine.closeForSignOut(userId) {
                    val pending = if (discardUnsynced) 0 else pendingWritesOrUnknown { engine.countPendingLocalWrites(userId) }
                    val warning = unsyncedChangesFor(pending, saveBlockerOf(pushed))
                    if (warning == null) {
                        signOutWipeDao?.wipeSignedOutAccount(userId)
                        engine.hydration.forget(userId)
                    }
                    warning
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                engine.reopenSync(userId)
                throw cancelled
            } catch (_: Exception) {
                unsyncedChangesFor(PENDING_UNKNOWN, saveBlockerOf(pushed))
            }
            if (question != null) {
                // Nothing was touched and the user is still signed in, so sync has to resume — otherwise
                // "Stay signed in" leaves them with a device that never syncs again.
                engine.reopenSync(userId)
                return question
            }
        }

        analytics?.capture(AnalyticsEvents.USER_SIGNED_OUT)
        analytics?.reset()
        finishSignOut(userId)
        return SignOutOutcome.SignedOut
    }

    // Publishing null removes the signed-in UI and cancels its scope. Once the decision to
    // sign out is final, finish unregistering this device and removing its credentials.
    private suspend fun finishSignOut(userId: String?) = withContext(NonCancellable) {
        _currentUserId.value = null
        _suggestedProfileName.value = null
        initialAccountStatus = null
        savedUserId = null
        mirroredEmail = null
        if (userId != null) runCatching { pushController?.unregisterCurrentToken(userId) }
        runCatching { secureStorage?.clear() }
        runCatching { client.auth.signOut() }
        Unit
    }

    override suspend fun requestAccountDeletion(): AppResult<Long> =
        accountLock.withLock { requestAccountDeletionLocked() }

    private suspend fun requestAccountDeletionLocked(): AppResult<Long> {
        // Server-side: starts the 30-day countdown only (security-definer RPC), nothing is deleted yet.
        // Only sign out once the server confirms (data/AGENTS.md Rule 9: never wipe local state ahead of
        // the server) — a network failure here must surface as an error with the account still live and
        // the user still signed in, not a silent sign-out with the deletion never actually requested.
        // Local Room state is otherwise left intact: the request may still be cancelled within the grace
        // period, and a same-device cancel-then-sign-back-in should resync cheaply, not from empty.
        val result = runCatching { client.postgrest.rpc("request_account_deletion").decodeAs<Long>() }
        return result.fold(
            onSuccess = { purgeAt ->
                analytics?.capture(AnalyticsEvents.ACCOUNT_DELETION_REQUESTED)
                // Best-effort Apple token revoke (Guideline 5.1.1(v) / Apple Sign In native plan §5
                // P4), while the session this call authenticates with is still live — must run BEFORE
                // signOut below. Revoked at request time rather than at the 30-day purge because
                // purge_deleted_accounts runs on a schedule with no outbound-HTTP path (pg_net isn't
                // installed on this project); request time is a live, synchronous, already-authenticated
                // call the client is making anyway. A user who never linked Apple, or a flaky Apple
                // endpoint, must never block or fail the deletion countdown.
                runCatching { callAppleEdgeFunction("apple-revoke-token", "{}") }
                finishSignOut(_currentUserId.value?.value)
                purgeAt.asOk()
            },
            onFailure = { AppError.Unexpected(it).asErr() },
        )
    }

    override suspend fun cancelAccountDeletion(): AppResult<Unit> =
        runCatching {
            client.postgrest.rpc("cancel_account_deletion")
            analytics?.capture(AnalyticsEvents.ACCOUNT_DELETION_CANCELLED)
            AppResult.Ok(Unit)
        }.getOrElse { AppError.Unexpected(it).asErr() }

    override suspend fun pendingDeletionAt(): AppResult<Long?> {
        val uid = client.auth.currentUserOrNull()?.id ?: return AppResult.Ok(null)
        return runCatching {
            client
                .from("users")
                .select(Columns.list("deletion_requested_at")) { filter { eq("id", uid) } }
                .decodeSingleOrNull<PendingDeletionRow>()
                ?.deletionRequestedAt
                ?.let { requestedAt -> requestedAt + GRACE_PERIOD_MS }
        }.fold(
            onSuccess = { it.asOk() },
            onFailure = { AppError.Unexpected(it).asErr() },
        )
    }

    /**
     * Upsert the live Supabase user into Room. When there's no local row yet, a RETURNING account already
     * has a real server `users` row (display name, base currency, payment handles, notification prefs), so
     * we SELECT and mirror THAT — never a fresh-stamped "You" default. Seeding a default here was a silent
     * profile-wipe: `mirrorCurrentUser` runs `syncNow` (push before pull), so the default's `now` timestamp
     * beat the server via `keepNewer` and the real profile was erased on every device (P0 #4). We seed the
     * default ONLY when the server confirms it has no row (a genuinely new account); on a network failure we
     * seed nothing and let the subsequent pull hydrate, rather than risk pushing a default over a real row.
     * An existing local row is left intact except its email, so a user's own edits survive a session refresh.
     */
    private suspend fun mirrorCurrentUser(fallbackName: String? = null, seedName: String? = null): String? {
        // All callers hold accountLock. Read the current session here, not a queued collector event.
        val current = client.auth.sessionStatus.value
        // Loading or failing to refresh is not a sign-out: only NotAuthenticated is. Treating them alike
        // sent anyone offline past their token's expiry to a sign-in screen they could not use.
        if (current is SessionStatus.Initializing || current is SessionStatus.RefreshFailure) return _currentUserId.value?.value
        val status = current as? SessionStatus.Authenticated
        val user = status?.session?.user
        if (user != null && _currentUserId.value?.value == user.id) {
            // The exchange and collector can both arrive. Never repeat admission, retry a failed
            // profile lookup behind the user's back, or start a second sync on the second arrival.
            if (mirroredEmail != user.email) {
                try {
                    userDao.getById(user.id)?.let { updateEmail(it, user.email) }
                    mirroredEmail = user.email
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Keep the collector alive. A later session refresh can retry the email update.
                    Log.w("Could not update the profile email")
                }
            }
            return user.id
        }
        _currentUserId.value = null
        _suggestedProfileName.value = null
        initialAccountStatus = null
        savedUserId = null
        if (user == null) return null

        _admittingAccount.value = true
        try {
            return admitAccount(status, user, fallbackName, seedName)
        } finally {
            _admittingAccount.value = false
        }
    }

    /**
     * Opens the account saved on this device without waiting for its session to be refreshed.
     *
     * Only for a finished profile whose rows this cache already belongs to, so it can never claim or wipe
     * another account's data; everything else goes through [admitAccount] once the session is live.
     */
    private suspend fun admitSavedAccount() {
        val started = TimeSource.Monotonic.markNow()
        try {
            val engine = syncEngine ?: return
            val user = client.auth.sessionManager.loadSessionOrNull()?.user ?: return
            if (!engine.ownsCache(user.id) || !hasCompletedProfile(userDao.getById(user.id)?.displayName)) return
            engine.reopenSync(user.id)
            savedUserId = user.id
            _currentUserId.value = UserId(user.id)
            analytics?.unlinkAccount(user.id)
            analytics?.capture(AnalyticsEvents.USER_SIGNED_IN)
            Log.d("Auth saved account: ${started.elapsedNow().inWholeMilliseconds}ms")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Log.w("Could not open the saved account; waiting for the session")
        }
    }

    private suspend fun updateEmail(existing: UserEntity, email: String?) {
        if (existing.email != email) userDao.upsert(existing.copy(email = email, updatedAt = clock.nowEpochMillis()))
    }

    private suspend fun admitAccount(
        status: SessionStatus.Authenticated,
        user: UserInfo,
        fallbackName: String?,
        seedName: String?,
    ): String? {
        val started = TimeSource.Monotonic.markNow()
        val issue = try {
            val restored = when (val source = status.source) {
                SessionSource.Storage -> true
                is SessionSource.Refresh -> source.oldSession.user?.id == user.id
                else -> false
            }
            val blocked = syncEngine?.prepareAccount(user.id, restored) {
                secureStorage?.clear()
                analytics?.reset()
            }
            Log.d("Auth cache admission: ${started.elapsedNow().inWholeMilliseconds}ms")
            if (blocked == null && client.auth.currentUserOrNull()?.id == user.id) {
                val nameKey = "onboarding_name_${user.id}"
                val savedName = try {
                    if (!fallbackName.isNullOrBlank()) secureStorage?.putString(nameKey, fallbackName)
                    secureStorage?.getString(nameKey)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                _suggestedProfileName.value = fallbackName?.takeIf { it.isNotBlank() } ?: providerName(user) ?: savedName
                val existing = userDao.getById(user.id)
                if (existing == null) {
                    initialAccountStatus = user.id to loadMissingProfile(user, seedName)
                } else {
                    updateEmail(existing, user.email)
                }
            }
            blocked
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            CacheIssue.Unavailable
        }
        if (client.auth.currentUserOrNull()?.id != user.id) return null
        _cacheIssue.value = issue
        if (issue != null) {
            // Drop the unadmitted device session only. Never sign out other devices.
            runCatching { client.auth.clearSession() }
            return null
        }
        syncEngine?.reopenSync(user.id)
        mirroredEmail = user.email
        _currentUserId.value = UserId(user.id)
        analytics?.unlinkAccount(user.id)
        analytics?.capture(AnalyticsEvents.USER_SIGNED_IN)
        // SyncManager catches up on signed-in + foreground. Start exactly one initial sync.
        if (syncManager == null) scope.launch { syncEngine?.syncNow(user.id) }
        return user.id
    }

    private suspend fun loadMissingProfile(user: UserInfo, seedName: String?): AppResult<AccountStatus> {
        val start = TimeSource.Monotonic.markNow()
        val (serverRow, deletion) = try {
            val response = client.from("users").select(Columns.ALL) { filter { eq("id", user.id) } }
            response.decodeList<UserEntity>().singleOrNull() to
                response.decodeList<PendingDeletionRow>().singleOrNull()?.deletionRequestedAt
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Unknown is not a new account. Do not seed a row or overwrite a real profile.
            return AppError.Unexpected(failure).asErr()
        } finally {
            Log.d("Auth mirror profile: ${start.elapsedNow().inWholeMilliseconds}ms")
        }
        if (client.auth.currentUserOrNull()?.id != user.id) return AppError.SessionExpired.asErr()
        // A pull may have supplied the row during a retry. Preserve any newer local edits.
        val local = userDao.getById(user.id)
        if (local == null) {
            val now = clock.nowEpochMillis()
            userDao.upsert(
                serverRow ?: UserEntity(
                    id = user.id,
                    displayName = seedName ?: PLACEHOLDER_NAME,
                    email = user.email,
                    baseCurrency = "USD",
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        return resolveAccountStatus(local?.displayName, profileStatus(serverRow?.displayName ?: seedName, deletion).asOk())
    }

    private fun profileStatus(name: String?, deletionRequestedAt: Long?) = AccountStatus(
        needsOnboarding = !hasCompletedProfile(name),
        pendingDeletionAt = deletionRequestedAt?.let { it + GRACE_PERIOD_MS },
    )

    /** Best-effort display name from OAuth provider metadata (`full_name` / `name`). */
    private fun providerName(user: UserInfo): String? {
        val md = user.userMetadata ?: return null
        val raw = md["full_name"] ?: md["name"] ?: return null
        return (raw as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private companion object {
        /** Seeded for a brand-new account that hasn't set a real name yet (also the onboarding sentinel). */
        const val PLACEHOLDER_NAME = "You"
        const val RESTORE_TIMEOUT_MS = 3_000L

        /** How long a session may keep loading before an empty list stops waiting for it. */
        const val SESSION_WAIT_MS = 5_000L

        /** Mirrors the grace period baked into `request_account_deletion`/`purge_deleted_accounts`. */
        const val GRACE_PERIOD_MS = 30L * 24 * 60 * 60 * 1000
    }
}

internal fun hasCompletedProfile(displayName: String?): Boolean =
    !displayName.isNullOrBlank() && displayName.trim() != "You"

/** Preserve a completed local profile during an offline launch, without inventing a new account. */
internal fun resolveAccountStatus(localName: String?, remote: AppResult<AccountStatus>): AppResult<AccountStatus> =
    when (remote) {
        is AppResult.Ok -> remote.value.copy(needsOnboarding = remote.value.needsOnboarding && !hasCompletedProfile(localName)).asOk()
        is AppResult.Err -> if (hasCompletedProfile(localName)) AccountStatus(needsOnboarding = false).asOk() else remote
    }

/**
 * "We could not tell how much is unsaved." Negative rather than a large positive so it can never be
 * mistaken for a real count by a caller that only tests `> 0`.
 */
internal const val PENDING_UNKNOWN = -1

/**
 * How many local writes have not reached the server, or [PENDING_UNKNOWN] when the count itself threw.
 *
 * **Failing closed is the entire point.** This one read stands between a push we cannot fully trust and
 * permanently destroying the only copy of someone's expenses, and it used to be
 * `.getOrDefault(0)` — "nothing pending, safe to wipe" — which is the single most permissive answer
 * available. A DB read failing is not evidence that there is nothing to lose.
 */
internal suspend fun pendingWritesOrUnknown(count: suspend () -> Int): Int = runCatching { count() }.getOrDefault(PENDING_UNKNOWN)

/**
 * The question sign-out has to ask before wiping, or null when there is nothing to ask and the cache
 * may go.
 *
 * Only an actual zero authorises the wipe. [PENDING_UNKNOWN] becomes `UnsyncedChanges(null)` — we stop
 * and ask, without inventing a number we were not able to take.
 */
internal fun unsyncedChangesFor(
    pending: Int,
    blocker: SaveBlocker? = null,
): SignOutOutcome.UnsyncedChanges? = if (pending == 0) null else SignOutOutcome.UnsyncedChanges(pending.takeIf { it > 0 }, blocker)

/**
 * Whether the pre-sign-out save failed in a way a retry can fix.
 *
 * A 4xx is the server judging the rows themselves (RLS refusing rows this account does not own, a
 * rejected payload), so asking again gets the same answer. Transport failures and 5xx can clear up.
 * An expired session is grouped with refusals: retrying with the same dead token cannot succeed.
 */
internal fun saveBlockerOf(pushed: AppResult<Unit>?): SaveBlocker? {
    val error = (pushed as? AppResult.Err)?.error ?: return null
    return when (error) {
        is AppError.Network -> SaveBlocker.Connection
        is AppError.Backend -> if (error.status != null && error.status in 400..499) SaveBlocker.Refused else SaveBlocker.Connection
        AppError.NotAuthorized, AppError.SessionExpired, is AppError.Conflict, is AppError.Validation -> SaveBlocker.Refused
        is AppError.Unexpected -> SaveBlocker.Connection
    }
}

/** Narrow projection of `public.users` for [SupabaseAuthSession.pendingDeletionAt]. */
@Serializable
private data class PendingDeletionRow(
    @SerialName("deletion_requested_at") val deletionRequestedAt: Long? = null,
)

@Serializable
private data class AccountProfileRow(
    @SerialName("display_name") val displayName: String,
    @SerialName("deletion_requested_at") val deletionRequestedAt: Long? = null,
)

/** Body for the `apple-link-token` edge function call in [SupabaseAuthSession.linkAppleToken]. */
@Serializable
private data class LinkAppleTokenReq(
    val authorizationCode: String,
)

/** Seeded test personas live on this non-routable domain; debug builds relay their OTPs (see `debug-otp-relay`). */
private const val DEBUG_TEST_EMAIL_DOMAIN = "@sharecost.test"

/** Body for the `debug-otp-relay` edge function call in [SupabaseAuthSession.relayDebugOtp]. */
@Serializable
private data class DebugOtpReq(
    val email: String,
)

/**
 * Why a sign-in code was not sent. The backend's own text is dropped because it can repeat the address.
 * A rate limit gets its own answer (429), because the fix is to wait, not to retype anything.
 */
internal fun emailSendError(failure: Throwable): AppError {
    val message = failure.message.orEmpty().lowercase()
    if ("over_email_send_rate_limit" in message || "rate limit" in message) {
        return AppError.Backend(status = 429, code = "over_email_send_rate_limit", detail = null)
    }
    return when (failure) {
        is RestException -> AppError.Backend(status = failure.statusCode, code = failure.error, detail = null)
        else -> SyncEngine.classifySyncError(failure)
    }
}

/** For the log: the kind of failure only, never a message that could hold the address. */
private fun AppError.logLabel(): String =
    when (this) {
        is AppError.Network -> "network ${kind.name}"
        is AppError.Backend -> "backend $status"
        is AppError.Unexpected -> "unexpected ${cause::class.simpleName}"
        else -> this::class.simpleName.orEmpty()
    }
