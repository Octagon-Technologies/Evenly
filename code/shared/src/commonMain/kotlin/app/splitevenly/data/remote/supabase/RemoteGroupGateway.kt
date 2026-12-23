package app.splitevenly.data.remote.supabase

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.AppError
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.group.ClaimLine
import app.splitevenly.domain.group.ClaimPreview
import app.splitevenly.domain.group.InvitePreview
import app.splitevenly.domain.group.UnclaimedName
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
    val authoritativeInvites: Boolean get() = false
    /** Null when this is a local-only group. A network failure can queue the candidate locally. */
    suspend fun addName(groupId: String, name: String, userId: String, memberId: String, actorId: String, now: Long): AppResult<MobileNameWrite>? = null

    suspend fun previewInvite(token: String): AppResult<InvitePreview?>? = null

    suspend fun inviteClaimPreview(token: String, placeholderId: String): AppResult<ClaimPreview?>? = null

    /** Server-acknowledged join. Null member is the offline/fake gateway's legacy contract. */
    suspend fun confirmInvite(token: String, userId: String, memberId: String): AppResult<ConfirmedInvite?> =
        when (val result = resolveForJoin(token)) {
            is AppResult.Err -> result
            is AppResult.Ok -> AppResult.Ok(result.value?.let { ConfirmedInvite(it, null) })
        }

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
    private val sync: SyncEngine,
) : RemoteGroupGateway {
    override val authoritativeInvites = true

    override suspend fun addName(
        groupId: String,
        name: String,
        userId: String,
        memberId: String,
        actorId: String,
        now: Long,
    ): AppResult<MobileNameWrite>? {
        val outcome = sync.withAccountSync<AppResult<MobileNameWrite?>>(actorId) {
            val knownGroup = db.rowSyncStateDao().forTable("groups").any { it.rowId == groupId }
            if (!knownGroup) return@withAccountSync AppResult.Ok(null)
            try {
                val result = client.postgrest.rpc("add_mobile_group_name", MobileNameParams(groupId, name, userId, memberId, now))
                    .decodeAs<MobileNameWrite>()
                db.cachePreview(null, listOf(result.user), listOf(result.member), refreshExisting = true)
                AppResult.Ok(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppResult.Err(SyncEngine.classifySyncError(e))
            }
        } ?: return AppResult.Err(AppError.SessionExpired)
        return when (outcome) {
            is AppResult.Err -> outcome
            is AppResult.Ok -> outcome.value?.let { AppResult.Ok(it) }
        }
    }

    override suspend fun previewInvite(token: String): AppResult<InvitePreview?> =
        try {
            val preview = client.postgrest.rpc("preview_mobile_group_invite", ResolveByTokenParams(token.trim()))
                .decodeAs<MobileInvitePreview?>()
            AppResult.Ok(preview?.toDomain())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Err(SyncEngine.classifySyncError(e))
        }

    override suspend fun inviteClaimPreview(token: String, placeholderId: String): AppResult<ClaimPreview?> =
        try {
            val history = client.postgrest.rpc("preview_mobile_invite_claim", InviteClaimParams(token.trim(), placeholderId))
                .decodeAs<MobileInviteClaim?>()
            AppResult.Ok(history?.toDomain())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Err(SyncEngine.classifySyncError(e))
        }

    override suspend fun confirmInvite(token: String, userId: String, memberId: String): AppResult<ConfirmedInvite?> =
        sync.withAccountSync(userId) {
            try {
                // Make the real account's name visible before a membership doorbell can fire.
                sync.pushOwnProfileLocked(userId)
                val confirmed = client.postgrest
                    .rpc("confirm_mobile_group_invite", ConfirmInviteParams(token.trim(), memberId))
                    .decodeAs<ConfirmedInvite?>()
                if (confirmed != null) {
                    val member = requireNotNull(confirmed.member)
                    check(member.userId == userId && member.status == MemberEntity.STATUS_ACTIVE)
                    db.cacheConfirmedInvite(confirmed.group, member)
                }
                AppResult.Ok(confirmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppResult.Err(SyncEngine.classifySyncError(e))
            }
        } ?: AppResult.Err(AppError.SessionExpired)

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
    refreshExisting: Boolean = false,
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
                val land = local == null || (refreshExisting && local.updatedAt <= user.updatedAt)
                if (land) userDao().upsert(user)
                if (land || local == user) seen += RowSyncStateEntity("users", user.id, rowFingerprint(user))
            }
            for (row in members) {
                val local = memberDao().getMember(row.groupId, row.userId)
                val land = local == null || (refreshExisting && local.updatedAt <= row.updatedAt)
                if (land) {
                    if (refreshExisting) memberDao().adoptServerId(row.groupId, row.userId, row.id)
                    memberDao().upsert(row)
                }
                if (land || local == row) seen += RowSyncStateEntity("members", row.id, rowFingerprint(row))
            }
            if (seen.isNotEmpty()) rowSyncStateDao().upsertAll(seen)
        }
    }
}

@Serializable
data class ConfirmedInvite(val group: GroupEntity, val member: MemberEntity?)

@Serializable
private data class ConfirmInviteParams(
    @SerialName("p_token") val token: String,
    @SerialName("p_member_id") val memberId: String,
)

@Serializable
private data class MobileInvitePreview(
    @SerialName("group_id") val groupId: String,
    val name: String,
    val emoji: String,
    @SerialName("member_names") val memberNames: List<String>,
    val candidates: List<MobileInviteCandidate>,
    @SerialName("already_member") val alreadyMember: Boolean,
) {
    fun toDomain() = InvitePreview(GroupId(groupId), name, emoji, memberNames, candidates.map { it.toDomain() }, alreadyMember)
}

@Serializable
private data class MobileInviteCandidate(
    @SerialName("user_id") val userId: String,
    @SerialName("display_name") val name: String,
    @SerialName("expense_count") val expenseCount: Int,
    @SerialName("owed_subunits") val owedSubunits: Long,
    val currency: String?,
    @SerialName("currency_count") val currencyCount: Int,
) {
    fun toDomain() = UnclaimedName(UserId(userId), name, expenseCount, owedSubunits,
        currency.takeIf { currencyCount == 1 }, currencyCount > 1)
}

@Serializable
private data class InviteClaimParams(
    @SerialName("p_token") val token: String,
    @SerialName("p_user_id") val placeholderId: String,
)

@Serializable
private data class MobileInviteClaim(
    @SerialName("display_name") val name: String,
    val owed: List<MobileClaimLine>,
    val paid: List<MobileClaimLine>,
) {
    fun toDomain(): ClaimPreview {
        val currencies = (owed + paid).map { it.currency }.distinct()
        return ClaimPreview(name, owed.map { it.toDomain() }, paid.map { it.toDomain() },
            owed.sumOf { it.amountSubunits }, currencies.singleOrNull())
    }
}

@Serializable
private data class MobileClaimLine(
    val title: String,
    @SerialName("amount_subunits") val amountSubunits: Long,
    val currency: String,
) {
    fun toDomain() = ClaimLine(title, amountSubunits, currency)
}

private suspend fun EvenlyDatabase.cacheConfirmedInvite(group: GroupEntity, member: MemberEntity) {
    useWriterConnection { writer ->
        writer.immediateTransaction {
            val seen = mutableListOf<RowSyncStateEntity>()
            val cached = groupDao().getById(group.id)
            if (cached == null) groupDao().upsert(group)
            if (cached == null || cached == group) {
                seen += RowSyncStateEntity("groups", group.id, rowFingerprint(group))
            }
            // A parallel join from another device may have established a different membership row id.
            // Replace the cache's provisional key; ledger references are to user ids, not membership ids.
            memberDao().adoptServerId(member.groupId, member.userId, member.id)
            memberDao().upsert(member)
            seen += RowSyncStateEntity("members", member.id, rowFingerprint(member))
            rowSyncStateDao().upsertAll(seen)
        }
    }
}

@Serializable
data class MobileNameWrite(val created: Boolean, val user: UserEntity, val member: MemberEntity)

@Serializable
private data class MobileNameParams(
    @SerialName("p_group_id") val groupId: String,
    @SerialName("p_name") val name: String,
    @SerialName("p_user_id") val userId: String,
    @SerialName("p_member_id") val memberId: String,
    @SerialName("p_now") val now: Long,
)
