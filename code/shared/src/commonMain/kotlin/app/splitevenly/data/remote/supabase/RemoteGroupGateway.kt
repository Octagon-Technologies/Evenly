package app.splitevenly.data.remote.supabase

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import app.splitevenly.core.error.AppResult
import app.splitevenly.data.db.entity.RowSyncStateEntity
import app.splitevenly.data.db.entity.rowFingerprint
import io.github.jan.supabase.postgrest.from
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.UserEntity
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException

@Serializable
private data class ResolveByTokenParams(
    @SerialName("p_token") val pToken: String,
)

/**
 * Server-side group lookup for join-by-link (F7). The local-first [joinByToken] resolves the invite
 * token against the Room cache, which fails for a group this device has never synced
 * (`GROUP_NOT_CACHED`). This gateway asks the server directly so a cross-device join works.
 *
 * Bound only when Supabase is configured; [GroupRepositoryImpl] takes it as an optional dependency and
 * falls back to the local-only behaviour when it's null.
 */
interface RemoteGroupGateway {
    /** Read the current server token through membership RLS. A local UUID alone is not a link. */
    suspend fun currentInvite(groupId: String): String? = null

    /** Looking at an ordinary invite is read-only. Cache the group only on join. */
    suspend fun resolveByToken(token: String): GroupEntity?

    /**
     * The quick split a `/s/<bill token>` link belongs to, caching the row; null for an unknown, dead or
     * non-quick link. Joining then goes through the ordinary invite path with the row's invite token.
     */
    suspend fun resolveQuickSplitByBillToken(token: String): GroupEntity? = null

    /**
     * [resolveByToken] for the join path. A failed call is an error rather than "not found", because the
     * server records this account's join grant on the same call, so a join must never proceed without it.
     */
    suspend fun resolveForJoin(token: String): AppResult<GroupEntity?> = AppResult.Ok(resolveByToken(token))
}

class SupabaseRemoteGroupGateway(
    private val client: SupabaseClient,
    private val db: EvenlyDatabase,
) : RemoteGroupGateway {
    /**
     * Goes through the `resolve_group_by_invite_token` RPC rather than selecting `groups` directly.
     *
     * `groups` is membership-scoped, and a joiner is by definition not a member yet. An RLS predicate
     * cannot see the query's WHERE clause, so no policy can express "allow this row because they
     * supplied its token" — any policy permitting this read permits reading every group in the
     * database. The RPC is `security definer`, which moves the token match inside the function where
     * it is the authorisation check rather than a filter the caller chose.
     */
    override suspend fun currentInvite(groupId: String): String? =
        client.from("groups").select {
            filter { eq("id", groupId) }
        }.decodeList<GroupEntity>().singleOrNull { it.id == groupId && it.deletedAt == null }?.inviteToken

    override suspend fun resolveByToken(token: String): GroupEntity? =
        try {
            val group =
                client.postgrest
                    .rpc("resolve_group_by_invite_token", ResolveByTokenParams(token.trim()))
                    // `returns setof groups`, so the body is an array of at most one row.
                    .decodeList<GroupEntity>()
                    .firstOrNull()
            // An older client may have saved this exact preview without its fingerprint.
            // A missing or locally changed row is never replaced just by looking at a link.
            if (group != null) db.cachePreview(group, insertGroup = false)
            group
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    override suspend fun resolveForJoin(token: String): AppResult<GroupEntity?> =
        try {
            val group =
                client.postgrest
                    .rpc("resolve_group_by_invite_token", ResolveByTokenParams(token.trim()))
                    .decodeList<GroupEntity>()
                    .firstOrNull()
            if (group != null) db.cachePreview(group)
            AppResult.Ok(group)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Err(SyncEngine.classifySyncError(e))
        }

    override suspend fun resolveQuickSplitByBillToken(token: String): GroupEntity? =
        try {
            val group =
                client.postgrest
                    .rpc("resolve_quick_split_by_bill_token", ResolveByTokenParams(token.trim()))
                    .decodeList<GroupEntity>()
                    .firstOrNull()
            if (group != null) {
                db.cachePreview(group)
                cacheQuickSplitNames(token.trim())
            }
            group
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    /**
     * Caches the quick split's unclaimed typed-in names (users + members rows), because the join screen
     * reads them from Room and a joiner's device has never synced the group. Best-effort: without them
     * the join still works, it just cannot offer the names.
     */
    private suspend fun cacheQuickSplitNames(token: String) {
        try {
            val names =
                client.postgrest
                    .rpc("quick_split_names_by_bill_token", ResolveByTokenParams(token))
                    .decodeAs<QuickSplitNames>()
            db.cachePreview(null, names.users, names.members)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Unit
        }
    }
}

@Serializable
private data class QuickSplitNames(
    val users: List<UserEntity> = emptyList(),
    val members: List<MemberEntity> = emptyList(),
)

/** Preview rows are server reads. Never mark a different, locally edited row as acknowledged. */
internal suspend fun EvenlyDatabase.cachePreview(
    group: GroupEntity?,
    users: List<UserEntity> = emptyList(),
    members: List<MemberEntity> = emptyList(),
    insertGroup: Boolean = true,
) {
    useWriterConnection { writer ->
        writer.immediateTransaction {
            val seen = mutableListOf<RowSyncStateEntity>()
            if (group != null) {
                val local = groupDao().allForSync().firstOrNull { it.id == group.id }
                if (local == null && insertGroup) groupDao().upsert(group)
                if ((local == null && insertGroup) || local == group) {
                    seen += RowSyncStateEntity("groups", group.id, rowFingerprint(group))
                }
            }
            for (user in users) {
                val local = userDao().getById(user.id)
                if (local == null) userDao().upsert(user)
                if (local == null || local == user) seen += RowSyncStateEntity("users", user.id, rowFingerprint(user))
            }
            for (row in members) {
                val local = memberDao().getMember(row.groupId, row.userId)
                if (local == null) memberDao().upsert(row)
                if (local == null || local == row) seen += RowSyncStateEntity("members", row.id, rowFingerprint(row))
            }
            if (seen.isNotEmpty()) rowSyncStateDao().upsertAll(seen)
        }
    }
}
