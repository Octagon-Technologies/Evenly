package app.splitevenly.data.remote.supabase

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.platform.PushService
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Wire DTO for `device_tokens` — the FCM/APNs token is the PK (snake_case via the client serializer). */
@Serializable
data class DeviceTokenRow(
    val id: String,
    val userId: String,
    val platform: String,
    val updatedAt: Long,
)

/**
 * Push registration + delivery glue (F7). Re-exposes nothing itself; it just connects the platform
 * [PushService] streams to the rest of the app:
 *  - registers the device's FCM token against the signed-in user (`device_tokens`) so a server-side
 *    sender can target it,
 *  - on every delivered push, pulls fresh data (the payload is a nudge; the DB is authoritative).
 *
 * Token registration retries while the account remains current. The actual *sending* of a
 * push is a server/edge-function concern, out of the client's scope.
 */
@OptIn(ExperimentalTime::class)
class PushController(
    private val pushService: PushService,
    private val syncEngine: SyncEngine,
    private val client: SupabaseClient,
    private val clock: Clock = Clock.System,
) {
    private val registrations = Mutex()

    fun bind(
        scope: CoroutineScope,
        currentUserId: StateFlow<UserId?>,
    ) {
        // A new session or token cancels the old retry loop.
        scope.launch {
            currentUserId.collectLatest { uid ->
                if (uid == null) return@collectLatest
                pushService.tokenRefreshes.onStart { emit("") }.collectLatest {
                    registerInstallation(
                        active = { currentUserId.value == uid },
                        token = { (pushService.currentToken() as? AppResult.Ok)?.value },
                        register = { token ->
                            registrations.withLock {
                                if (currentUserId.value == uid) upsert(uid.value, token) else Registration.Retry
                            }
                        },
                        rotate = { pushService.deleteToken() },
                    )
                }
            }
        }
        // A delivered push → pull the authoritative data (and let the UI's flows update).
        scope.launch {
            pushService.messages.collect { currentUserId.value?.let { syncEngine.pull(it.value) } }
        }
    }

    private suspend fun upsert(userId: String, token: String): Registration =
        try {
            client.from("device_tokens").upsert(
                DeviceTokenRow(id = token, userId = userId, platform = PLATFORM, updatedAt = clock.nowEpochMillis()),
            )
            Registration.Saved
        } catch (e: CancellationException) {
            throw e
        } catch (e: PostgrestRestException) {
            // Never relax ownership RLS or transfer another account's token by ID.
            if (e.code == "42501") Registration.Rotate else Registration.Retry
        } catch (_: Exception) {
            Registration.Retry
        }

    /**
     * Drop this device's `device_tokens` row for [userId], so notifications for the account that just
     * signed out stop arriving here.
     *
     * Registration only ever *upserts*, so before this existed the server went on believing this handset
     * belonged to A after A signed out. Every push for one of A's groups then rendered A's group name,
     * expense title and amount on the lock screen of a phone A no longer had a session on — and, until
     * B's sign-in completed and re-registered the token, on B's phone. It also woke
     * `PushController.bind`'s pull, which is the vector the sign-out fence exists to close.
     *
     * Must run while A's session can still authenticate the delete, i.e. before `client.auth.signOut()`.
     * Best-effort like the rest of sign-out: a denied rebind requests a fresh provider token, and
     * refusing to sign out because a DELETE failed is a dead end. A hard delete is correct and
     * deliberate here — `device_tokens` is the one table `data/AGENTS.md` names as ephemeral,
     * non-financial data that carries no tombstone.
     */
    suspend fun unregisterCurrentToken(userId: String) {
        registrations.withLock {
            val token = (pushService.currentToken() as? AppResult.Ok)?.value
            if (token != null) {
                runCatching {
                    client.from("device_tokens").delete {
                        filter {
                            eq("id", token)
                            eq("user_id", userId)
                        }
                    }
                }
            }
            // Also retire the provider route, even if the database is offline.
            pushService.deleteToken()
        }
    }

    private companion object {
        const val PLATFORM = "fcm"
    }
}

internal enum class Registration { Saved, Rotate, Retry }

internal suspend fun registerInstallation(
    active: () -> Boolean,
    token: suspend () -> String?,
    register: suspend (String) -> Registration,
    rotate: suspend () -> Unit,
) {
    var wait = 5_000L
    while (active()) {
        val current = token()
        if (!active()) return
        when (current?.let { register(it) } ?: Registration.Retry) {
            Registration.Saved -> return
            Registration.Rotate -> if (active()) rotate()
            Registration.Retry -> Unit
        }
        delay(wait)
        wait = (wait * 2).coerceAtMost(300_000L)
    }
}
