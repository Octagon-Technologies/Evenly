@file:OptIn(io.github.jan.supabase.annotations.SupabaseInternal::class, io.ktor.utils.io.InternalAPI::class, kotlin.time.ExperimentalTime::class)

package app.splitevenly.data.remote.supabase

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.data.auth.SupabaseAuthSession
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.MemoryCodeVerifierCache
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** A launch with a saved login, against a network that is down, slow, or refuses the token. */
class SavedAccountLaunchTest {
    private enum class Net { Down, Hanging, Up, Revoked }

    private class Server : HttpClientEngineBase("saved-account") {
        override val config = HttpClientEngineConfig()
        override val supportedCapabilities = setOf(io.ktor.client.plugins.HttpTimeoutCapability)

        @Volatile
        var net = Net.Down

        @Volatile
        var userRow = "[]"

        override suspend fun execute(data: HttpRequestData): HttpResponseData {
            val token = data.url.encodedPath.endsWith("/token")
            when (net) {
                Net.Down -> error("no route to host")
                Net.Hanging -> CompletableDeferred<Unit>().await()
                else -> Unit
            }
            val refused = token && net == Net.Revoked
            val body = when {
                refused -> """{"error":"invalid_grant","error_description":"revoked"}"""
                token -> Json.encodeToString(session("a", expiresIn = 1.hours))
                data.url.encodedPath.endsWith("/users") -> userRow
                else -> "[]"
            }
            return HttpResponseData(
                if (refused) HttpStatusCode.BadRequest else HttpStatusCode.OK, GMTDate(),
                headersOf(HttpHeaders.ContentType, "application/json"), HttpProtocolVersion.HTTP_1_1,
                ByteReadChannel(body), callContext(),
            )
        }
    }

    private class Launch(val db: EvenlyDatabase, val server: Server, val client: SupabaseClient, val sync: SyncEngine, val auth: SupabaseAuthSession)

    /** Seeds [owner]'s cache and [expiresIn]'s worth of token for account "a", then starts the app. */
    private fun launch(
        net: Net,
        expiresIn: Duration,
        owner: String = "a",
        name: String = "Sam",
        block: suspend Launch.() -> Unit,
    ) = runTest {
        withContext(Dispatchers.Default) {
            val db = inMemoryTestDatabase()
            val server = Server().also { it.net = net }
            val client = createSupabaseClient("https://test.invalid", "fixture") {
                httpEngine = server
                install(Auth) {
                    autoLoadFromStorage = true
                    sessionManager = MemorySessionManager(session("a", expiresIn))
                    codeVerifierCache = MemoryCodeVerifierCache()
                    retryDelay = 50.milliseconds
                    enableLifecycleCallbacks = false
                    autoSetupPlatform = false
                }
                install(Postgrest)
            }
            val job = SupervisorJob()
            try {
                val sync = SyncEngine(client, db)
                sync.prepareAccount(owner, restoredSession = true) {}
                db.userDao().upsert(UserEntity(id = "a", displayName = name, createdAt = 1, updatedAt = 1))
                val auth = SupabaseAuthSession(client, db.userDao(), sync, scope = CoroutineScope(job + Dispatchers.Default))
                withTimeout(20_000) { Launch(db, server, client, sync, auth).block() }
            } finally {
                job.cancelAndJoin()
                client.close()
                db.close()
            }
        }
    }

    @Test
    fun expiredTokenOfflineOpensTheSavedAccountAndStaysSignedIn() = launch(Net.Down, expiresIn = (-2).hours) {
        assertEquals("a", auth.awaitRestoredSession()?.value)
        assertEquals(false, auth.savedAccountStatus()?.needsOnboarding)
        client.auth.sessionStatus.first { it is SessionStatus.RefreshFailure }
        sync.hydration.observe("a").first { it == HydrationState.Failed(offline = true) }
        assertEquals("a", auth.currentUserId.value?.value)
    }

    @Test
    fun tokenNearExpiryOfflineOpensTheSavedAccount() = launch(Net.Down, expiresIn = 5.minutes) {
        assertEquals("a", auth.awaitRestoredSession()?.value)
        assertIs<SessionStatus.Initializing>(client.auth.sessionStatus.value)
    }

    @Test
    fun aHangingServerDoesNotHoldUpTheSavedAccount() = launch(Net.Hanging, expiresIn = (-2).hours) {
        assertEquals("a", withTimeout(2_000) { auth.awaitRestoredSession() }?.value)
        assertEquals(false, auth.savedAccountStatus()?.needsOnboarding)
    }

    @Test
    fun refreshWithoutASessionReportsOfflineInsteadOfSuccess() = launch(Net.Down, expiresIn = (-2).hours) {
        auth.awaitRestoredSession()
        val result = assertIs<AppResult.Err>(sync.syncNow("a"))
        assertIs<AppError.Network>(result.error)
    }

    @Test
    fun reconnectingRestoresTheSessionAndStillFindsAPendingDeletion() = launch(Net.Down, expiresIn = (-2).hours) {
        auth.awaitRestoredSession()
        client.auth.sessionStatus.first { it is SessionStatus.RefreshFailure }
        server.userRow = """[{"display_name":"Sam","deletion_requested_at":1000}]"""
        server.net = Net.Up
        val status = assertIs<AppResult.Ok<app.splitevenly.domain.auth.AccountStatus>>(auth.accountStatus()).value
        assertTrue(status.pendingDeletionAt != null)
        assertEquals("a", auth.currentUserId.value?.value)
        assertIs<AppResult.Ok<Unit>>(sync.push("a"))
    }

    @Test
    fun aRevokedTokenStillSignsOut() = launch(Net.Revoked, expiresIn = (-2).hours) {
        client.auth.sessionStatus.first { it is SessionStatus.NotAuthenticated }
        auth.currentUserId.first { it == null }
        assertNull(auth.savedAccountStatus())
    }

    @Test
    fun aCacheOwnedBySomeoneElseIsNeverOpenedOffline() = launch(Net.Down, expiresIn = (-2).hours, owner = "b") {
        assertNull(auth.awaitRestoredSession())
        assertNull(auth.savedAccountStatus())
    }

    @Test
    fun anUnfinishedProfileWaitsForTheServer() = launch(Net.Down, expiresIn = (-2).hours, name = "You") {
        assertNull(auth.awaitRestoredSession())
        assertNull(auth.savedAccountStatus())
    }
}

private fun session(id: String, expiresIn: Duration) = UserSession(
    accessToken = "token-$id", refreshToken = "refresh-$id", expiresIn = 3600, tokenType = "bearer",
    user = UserInfo(aud = "authenticated", id = id), expiresAt = Clock.System.now() + expiresIn,
)
