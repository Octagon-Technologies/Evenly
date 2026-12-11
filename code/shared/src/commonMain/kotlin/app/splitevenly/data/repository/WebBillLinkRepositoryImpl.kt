package app.splitevenly.data.repository

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.remote.supabase.SavedBillLink
import app.splitevenly.data.remote.supabase.SyncEngine
import app.splitevenly.data.remote.supabase.WebBillLinkGateway
import app.splitevenly.data.remote.supabase.WebBillLinkStatusDto
import app.splitevenly.domain.expense.WebBillLinkState
import app.splitevenly.domain.expense.billClaimUrl
import app.splitevenly.domain.repository.WebBillLinkRepository
import app.splitevenly.platform.SecureStorage
import io.github.jan.supabase.exceptions.RestException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * [WebBillLinkRepository] over the `security definer` link RPCs.
 *
 * The server stores a stable token and its hash behind an RLS-closed table plus membership-checked RPCs.
 * [SecureStorage] is a local cache for quick rendering, not the source of truth, and the plaintext never
 * enters Room or the sync payload.
 *
 * Losing the cache is a normal state. `create` recovers the same token from the guarded RPC.
 *
 * [open] is one `save_bill` call: it sends the bill if this device hasn't, and returns the link. A server
 * without that function (or one that refuses part of the bill) gets the older route: check, then create.
 * On that route a bill made a moment ago is usually still in the debounced push queue, so the guard
 * answers "expense not found" until it lands; [sync] pushes it then and the call is retried once.
 */
@OptIn(ExperimentalTime::class)
class WebBillLinkRepositoryImpl(
    private val gateway: WebBillLinkGateway?,
    private val storage: SecureStorage,
    private val sync: SyncEngine? = null,
    private val clock: Clock = Clock.System,
) : WebBillLinkRepository {
    private fun tokenKey(expenseId: ExpenseId) = "$TOKEN_KEY_PREFIX${expenseId.value}"

    private fun pendingKey(expenseId: ExpenseId) = "$PENDING_KEY_PREFIX${expenseId.value}"

    override suspend fun status(
        expenseId: ExpenseId,
        actor: UserId,
    ): AppResult<WebBillLinkState> = call(actor) { gw -> gw.status(expenseId.value, actor.value).toState(expenseId) }

    override suspend fun cachedUrl(expenseId: ExpenseId): String? = storage.getString(tokenKey(expenseId))?.let { billClaimUrl(it) }

    override suspend fun open(
        expenseId: ExpenseId,
        actor: UserId,
    ): AppResult<WebBillLinkState> {
        val engine = sync
        if (gateway == null) return AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable))
        if (engine != null) {
            try {
                val link = engine.saveBill(expenseId.value, actor.value, mintLink = true, now = clock.nowEpochMillis())
                if (link != null) return AppResult.Ok(adopt(expenseId, link))
            } catch (e: CancellationException) {
                throw e
            } catch (e: RestException) {
                // The server answered and said no: an older server without save_bill, or a row it won't
                // take. The longer route below still works for both.
            } catch (e: Exception) {
                return AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable, cause = e))
            }
        }
        val status = status(expenseId, actor)
        if (status !is AppResult.Ok) return status
        val current = status.value
        val needsLink = current.revokedAt == null && (!current.isLive(clock.nowEpochMillis()) || current.url == null)
        return if (needsLink) create(expenseId, actor) else status
    }

    /** Cache a live token as [create] does; forget a turned-off one as [revoke] does. */
    private suspend fun adopt(
        expenseId: ExpenseId,
        link: SavedBillLink,
    ): WebBillLinkState {
        val token = link.token
        if (token != null) {
            storage.putString(tokenKey(expenseId), token)
        } else {
            storage.remove(tokenKey(expenseId))
        }
        storage.remove(pendingKey(expenseId))
        return WebBillLinkState(
            exists = token != null || link.revokedAt != null,
            url = token?.let { billClaimUrl(it) },
            createdAt = link.createdAt,
            expiresAt = link.expiresAt,
            revokedAt = link.revokedAt,
            openedAtByUser = emptyMap(),
        )
    }

    override suspend fun create(
        expenseId: ExpenseId,
        actor: UserId,
    ): AppResult<WebBillLinkState> =
        call(actor) { gw ->
            val proposed = storage.getString(pendingKey(expenseId))
            val now = clock.nowEpochMillis()
            val created = gw.create(expenseId.value, actor.value, now, proposed)
            // Store BEFORE reporting success. A crash between the two would leave a live link this device
            // can never render, which is exactly the state the token cache exists to prevent.
            storage.putString(tokenKey(expenseId), created.token)
            storage.remove(pendingKey(expenseId))
            // Built from the create reply, not a follow-up status call: that was a third serial round trip
            // on every first open. The RPC only ever returns a live, unrevoked link. Its true createdAt and
            // the web sessions are absent here; `status` (the claim-progress poll) is what reports opens.
            AppResult.Ok(
                WebBillLinkState(
                    exists = true,
                    url = billClaimUrl(created.token),
                    createdAt = null,
                    expiresAt = created.expiresAt,
                    revokedAt = null,
                    openedAtByUser = emptyMap(),
                ),
            )
        }

    override suspend fun revoke(
        expenseId: ExpenseId,
        actor: UserId,
    ): AppResult<WebBillLinkState> =
        call(actor) { gw ->
            gw.revoke(expenseId.value, actor.value, clock.nowEpochMillis())
            // Drop the plaintext too: a revoked token is worthless, and keeping it around only invites a
            // stale QR being shown at the next dinner.
            storage.remove(tokenKey(expenseId))
            storage.remove(pendingKey(expenseId))
            gw.status(expenseId.value, actor.value).toState(expenseId)
        }

    /** No gateway means no Supabase (offline build / tests): there is no link to speak of, and saying so
     *  is better than reporting an empty one, which would read as "nobody has ever shared this bill". */
    private suspend fun call(
        actor: UserId,
        block: suspend (WebBillLinkGateway) -> AppResult<WebBillLinkState>,
    ): AppResult<WebBillLinkState> {
        val gw = gateway ?: return AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable))
        return try {
            block(gw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val engine = sync
            if (engine == null || !e.isNotPushedYet()) return AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable, cause = e))
            engine.push(actor.value)
            try {
                block(gw)
            } catch (e2: CancellationException) {
                throw e2
            } catch (e2: Exception) {
                AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable, cause = e2))
            }
        }
    }

    /** The guard's refusal for a bill (or its membership row) the server has not received yet. */
    private fun Exception.isNotPushedYet(): Boolean {
        val text = message.orEmpty()
        return "expense not found" in text || "not an active member" in text
    }

    private suspend fun WebBillLinkStatusDto.toState(expenseId: ExpenseId): AppResult<WebBillLinkState> {
        val token = if (exists && revokedAt == null) storage.getString(tokenKey(expenseId)) else null
        return AppResult.Ok(
            WebBillLinkState(
                exists = exists,
                url = token?.let { billClaimUrl(it) },
                createdAt = createdAt,
                expiresAt = expiresAt,
                revokedAt = revokedAt,
                openedAtByUser = sessions.associate { UserId(it.userId) to it.openedAt },
            ),
        )
    }

    private companion object {
        const val TOKEN_KEY_PREFIX = "web_bill_token_"
        const val PENDING_KEY_PREFIX = "web_bill_pending_token_"
    }
}
