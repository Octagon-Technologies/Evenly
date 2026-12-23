package app.splitevenly.data.repository

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.asErr
import app.splitevenly.core.error.asOk
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.ExpenseDao
import app.splitevenly.data.db.dao.GroupDao
import app.splitevenly.data.db.dao.GroupPurgeDao
import app.splitevenly.data.db.dao.MemberDao
import app.splitevenly.data.db.dao.PlaceholderClaimAnswerDao
import app.splitevenly.data.db.dao.PlaceholderMergeDao
import app.splitevenly.data.db.dao.ReceiptDao
import app.splitevenly.data.db.dao.ShareDao
import app.splitevenly.data.db.dao.UserDao
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.PlaceholderClaimAnswerEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.RemoteGroupGateway
import app.splitevenly.domain.group.ClaimLine
import app.splitevenly.domain.group.ClaimPreview
import app.splitevenly.domain.group.DeletedGroup
import app.splitevenly.domain.group.Group
import app.splitevenly.domain.group.GroupDeleteImpact
import app.splitevenly.domain.group.GroupKind
import app.splitevenly.domain.group.Member
import app.splitevenly.domain.group.InvitePreview
import app.splitevenly.domain.group.MemberSnapshot
import app.splitevenly.domain.group.NewGroup
import app.splitevenly.domain.group.RecentlyDeleted
import app.splitevenly.domain.group.UnclaimedName
import app.splitevenly.domain.group.determineNextAdmin
import app.splitevenly.domain.people.duplicateNameOf
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.newId
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.EvAnalytics
import app.splitevenly.platform.PlaceholderClaimSources
import app.splitevenly.platform.ReceiptFileStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Local-first [GroupRepository] (04 §6.2/§6.3). Reads stream from Room; writes land in Room
 * immediately with a client-generated UUIDv7 id and stamped timestamps (steps 1–4 of the write
 * path). Pushing the mutation to Supabase (steps 5–7) is the sync worker's job — wired in S-1.
 */
@OptIn(ExperimentalTime::class)
class GroupRepositoryImpl(
    private val groupDao: GroupDao,
    private val memberDao: MemberDao,
    private val userDao: UserDao,
    private val expenseDao: ExpenseDao,
    // NOT an optional ctor dep: the placeholder merge is a money-correctness path, and a null-defaulted
    // "legacy behaviour" fallback here would be the blind reassignment this replaced.
    private val placeholderMergeDao: PlaceholderMergeDao,
    private val claimAnswerDao: PlaceholderClaimAnswerDao,
    private val clock: Clock = Clock.System,
    // Server-side invite-token resolution (F7); null in tests / offline stub → local-cache-only behaviour.
    private val remoteGroups: RemoteGroupGateway? = null,
    // Receipt sizes for the Storage section; null in tests → reports 0 bytes (optional-ctor-dep pattern).
    private val receiptDao: ReceiptDao? = null,
    // Analytics: null in unit tests (no PostHog context); production DI passes AndroidAnalytics.
    private val analytics: EvAnalytics? = null,
    // The local half of the 30-day purge; null in tests that never delete a group → purge is a no-op.
    private val groupPurgeDao: GroupPurgeDao? = null,
    // Sandbox bytes of queued receipt uploads, deleted with the group they belong to. Null in tests.
    private val receiptFiles: ReceiptFileStore? = null,
    // Lets a just-joined group pull its rows before the UI navigates in. Null in tests / offline stub.
    private val hydration: HydrationTracker? = null,
    // How many balances a delete would leave unpaid. Null in tests that never ask.
    private val shareDao: ShareDao? = null,
) : GroupRepository {
    override suspend fun addPlaceholder(
        groupId: GroupId,
        name: String,
        createdBy: UserId?,
    ): AppResult<Member> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return validationErr("name", AppError.Validation.Reason.Required)
        // The screens refuse a taken name with a message; this is the backstop for any caller that skips them.
        val taken = memberDao.observeActiveMembersWithUser(groupId.value).first().mapNotNull { it.displayName }
        if (duplicateNameOf(trimmed, taken) != null) return validationErr("name", AppError.Validation.Reason.Duplicate)
        val now = clock.nowEpochMillis()
        val userId = newId()
        val memberId = newId()
        if (createdBy != null) {
            when (val result = remoteGroups?.addName(groupId.value, trimmed, userId, memberId, createdBy.value, now)) {
                is AppResult.Ok -> {
                    if (!result.value.created) return validationErr("name", AppError.Validation.Reason.Duplicate)
                    analytics?.capture(AnalyticsEvents.PLACEHOLDER_ADDED, mapOf("group_id" to groupId.value))
                    val added = result.value
                    return Member(UserId(added.user.id), added.user.displayName, true, false, added.member.joinedAt).asOk()
                }
                is AppResult.Err -> if (result.error !is AppError.Network) return result
                null -> Unit
            }
        }
        // A placeholder is the users row PLUS the members row, so it is one write: every read that
        // matters JOINs the two, and the half that can survive on its own is invisible everywhere with no
        // screen offering a way to remove it (R9).
        userDao.createPlaceholder(
            UserEntity(
                id = userId,
                isPlaceholder = true,
                displayName = trimmed,
                email = null,
                placeholderGroupId = groupId.value,
                // Stamped here rather than inferred later: inferring the creator from the payer of the
                // earliest expense the name appears in is wrong whenever someone adds a person to a bill
                // they didn't pay for.
                createdBy = createdBy?.value,
                createdAt = now,
                updatedAt = now,
            ),
            MemberEntity(
                id = memberId,
                groupId = groupId.value,
                userId = userId,
                status = MemberEntity.STATUS_ACTIVE,
                isAdmin = false,
                joinedAt = now,
                createdAt = now,
                updatedAt = now,
            ),
        )
        analytics?.capture(AnalyticsEvents.PLACEHOLDER_ADDED, mapOf("group_id" to groupId.value))
        return Member(UserId(userId), displayName = trimmed, isPlaceholder = true, isAdmin = false, joinedAt = now).asOk()
    }

    override fun observeGroupsForUser(userId: UserId): Flow<List<Group>> =
        groupDao.observeGroupsForUser(userId.value).map { groups -> groups.map { it.toDomain() } }

    override fun observeArchivedGroupsForUser(userId: UserId): Flow<List<Group>> =
        groupDao.observeArchivedGroupsForUser(userId.value).map { groups -> groups.map { it.toDomain() } }

    override suspend fun findQuickSplitByBillToken(token: String): Group? =
        remoteGroups?.resolveQuickSplitByBillToken(token.trim())?.toDomain()

    override suspend fun findGroupByToken(token: String): Group? =
        (groupDao.findByInviteToken(token.trim()) ?: remoteGroups?.resolveByToken(token.trim()))?.toDomain()

    override suspend fun previewInvite(token: String, userId: UserId): AppResult<InvitePreview?> {
        remoteGroups?.previewInvite(token.trim())?.let { return it }
        val group = findGroupByToken(token) ?: return AppResult.Ok(null)
        val members = observeMembers(group.id).first()
        val candidates = observeUnclaimedNames(group.id, userId).first()
        return AppResult.Ok(
            InvitePreview(group.id, group.name, group.emoji, members.map { it.displayName ?: "Member" },
                candidates, members.any { it.userId == userId }),
        )
    }

    override suspend fun inviteClaimPreview(
        token: String, groupId: GroupId, placeholderId: UserId, name: String,
    ): AppResult<ClaimPreview?> =
        remoteGroups?.inviteClaimPreview(token, placeholderId.value)
            ?: AppResult.Ok(claimPreview(groupId, placeholderId, name))

    // Device-local per-process dedup so a group visited across many screens in one session only snapshots
    // once. Fallback for group-level analysis (F-1 §3): the PostHog wrapper's group() associates only ONE
    // "current group" globally on the singleton, which doesn't fit a user belonging to several groups at
    // once — a plain group_id property per event plus this occasional snapshot avoids that mismatch.
    private val snapshotSentForGroup = mutableSetOf<String>()

    override fun observeGroup(groupId: GroupId): Flow<Group?> =
        groupDao.observeById(groupId.value).map { it?.toDomain() }.onStart { maybeSnapshotGroup(groupId) }

    private suspend fun maybeSnapshotGroup(groupId: GroupId) {
        if (!snapshotSentForGroup.add(groupId.value)) return
        val group = groupDao.getById(groupId.value) ?: return
        val memberCount = memberDao.countActiveMembers(groupId.value)
        val expenseCount = expenseDao.getActiveByGroup(groupId.value).size
        val ageDays = ((clock.nowEpochMillis() - group.createdAt) / 86_400_000L).toInt()
        analytics?.capture(
            AnalyticsEvents.GROUP_SNAPSHOT,
            mapOf(
                "group_id" to groupId.value,
                "member_count" to memberCount,
                "expense_count" to expenseCount,
                "age_days" to ageDays,
            ),
        )
    }

    override fun observeMembers(groupId: GroupId): Flow<List<Member>> =
        memberDao.observeActiveMembersWithUser(groupId.value).map { rows -> rows.map { it.toDomain() } }

    override fun observeFormerNames(groupId: GroupId): Flow<Map<String, String>> =
        memberDao.observeFormerNames(groupId.value).map { names -> names.associate { it.userId to it.name } }

    override suspend fun isOwnQuickDraft(groupId: GroupId, viewer: UserId): Boolean =
        groupDao.isOwnQuickDraft(groupId.value, viewer.value)

    override fun observeStorageUsedBytes(groupId: GroupId): Flow<Long> =
        receiptDao?.observeTotalSizeBytesByGroup(groupId.value) ?: flowOf(0L)

    override suspend fun createGroup(input: NewGroup): AppResult<Group> {
        val name = input.name.trim()
        if (name.isEmpty()) return validationErr("name", AppError.Validation.Reason.Required)
        val emoji = input.emoji.trim()
        if (emoji.length > MAX_EMOJI_LENGTH) return validationErr("emoji", AppError.Validation.Reason.TooLong)

        val now = clock.nowEpochMillis()
        val groupId = newId()
        val creator = input.creatorUserId.value
        val group =
            GroupEntity(
                id = groupId,
                name = name,
                emoji = emoji,
                baseCurrency = input.baseCurrency,
                adminUserId = creator,
                inviteToken = newId(),
                createdAt = now,
                createdBy = creator,
                updatedAt = now,
                kind = if (input.kind == GroupKind.Quick) GroupEntity.KIND_QUICK else GroupEntity.KIND_GROUP,
            )
        val admin =
            MemberEntity(
                id = newId(),
                groupId = groupId,
                userId = creator,
                status = MemberEntity.STATUS_ACTIVE,
                isAdmin = true,
                joinedAt = now,
                createdAt = now,
                updatedAt = now,
            )
        groupDao.createGroupWithAdmin(group, admin)
        // A freshly created group always has exactly one member: the creator/admin row above.
        analytics?.capture(AnalyticsEvents.GROUP_CREATED, mapOf("group_id" to groupId, "member_count" to 1))
        return group.toDomain().asOk()
    }

    override suspend fun confirmInvite(token: String, userId: UserId): AppResult<Group> {
        val gateway = remoteGroups
        if (gateway?.authoritativeInvites != true) return joinByToken(token, userId)
        val cached = groupDao.findByInviteToken(token.trim())
        val membershipId = cached?.let { memberDao.getMember(it.id, userId.value)?.id } ?: newId()
        return when (val result = gateway.confirmInvite(token.trim(), userId.value, membershipId)) {
            is AppResult.Err -> result
            is AppResult.Ok -> {
                val confirmed = result.value
                    ?: return AppError.Backend(null, "GROUP_NOT_FOUND", "No group matches this invite link.").asErr()
                // Membership is already acknowledged and cached. The pull does not wait on unrelated
                // pending uploads, and the explicit group gate prevents partial contents from showing.
                hydration?.markGroupPending(confirmed.group.id)
                hydration?.refreshDetached(userId.value)
                analytics?.capture(AnalyticsEvents.GROUP_JOINED, mapOf("group_id" to confirmed.group.id))
                confirmed.group.toDomain().asOk()
            }
        }
    }

    override suspend fun joinByToken(
        token: String,
        userId: UserId,
        claimPlaceholderId: UserId?,
    ): AppResult<Group> {
        // Joining always asks the server unless this account is already an ACTIVE member here, even when
        // the group is cached: the server records this account's join grant on that call, and without the
        // grant it stores the membership as LEFT. A failed call writes nothing and is reported as-is, so a
        // rotated link or no network never turns into a membership the server will refuse.
        val trimmed = token.trim()
        val notFound =
            AppError.Backend(
                status = null,
                code = "GROUP_NOT_FOUND",
                detail = "No group matches this invite link.",
            )
        val cached = groupDao.findByInviteToken(trimmed)
        val activeCached =
            cached?.takeIf { memberDao.getMember(it.id, userId.value)?.status == MemberEntity.STATUS_ACTIVE }
        val group =
            when {
                activeCached != null -> {
                    activeCached
                }

                // Offline-only build (no Supabase configured): the local cache is all there is.
                remoteGroups == null -> {
                    cached ?: return notFound.asErr()
                }

                else -> {
                    when (val resolved = remoteGroups.resolveForJoin(trimmed)) {
                        is AppResult.Err -> return resolved
                        is AppResult.Ok -> resolved.value ?: return notFound.asErr()
                    }
                }
            }

        val existing = memberDao.getMember(group.id, userId.value)
        if (existing == null || existing.status != MemberEntity.STATUS_ACTIVE) {
            val now = clock.nowEpochMillis()
            val member =
                (
                    existing ?: MemberEntity(
                        id = newId(),
                        groupId = group.id,
                        userId = userId.value,
                        joinedAt = now,
                        createdAt = now,
                        updatedAt = now,
                    )
                ).copy(status = MemberEntity.STATUS_ACTIVE, leftAt = null, updatedAt = now)
            memberDao.upsert(member)
        }

        // Claim a placeholder identity as part of joining (the joiner picked "I'm Dave"): merge the
        // placeholder's history onto the real member so they don't have to reconcile manually. Guarded
        // to an actual placeholder of *this* group so a bad/forged id can't reassign an arbitrary user.
        if (claimPlaceholderId != null && claimPlaceholderId != userId) {
            val placeholder = userDao.getById(claimPlaceholderId.value)
            if (placeholder?.isPlaceholder == true && placeholder.placeholderGroupId == group.id) {
                reconcilePlaceholder(GroupId(group.id), claimPlaceholderId, userId)
                analytics?.capture(
                    AnalyticsEvents.PLACEHOLDER_CLAIMED,
                    mapOf("group_id" to group.id, "claim_source" to PlaceholderClaimSources.GROUP_JOIN),
                )
            }
        }
        analytics?.capture(AnalyticsEvents.GROUP_JOINED, mapOf("group_id" to group.id))
        // The membership is only local so far and the group's expenses are not on this device. Push the
        // membership and pull now rather than waiting for the doorbell, so the group opens populated; if
        // the pull fails the group stays pending and its screen shows a retry instead of "No expenses".
        hydration?.let {
            it.markGroupPending(group.id)
            it.retry(userId.value)
        }
        return group.toDomain().asOk()
    }

    override suspend fun leaveGroup(
        groupId: GroupId,
        userId: UserId,
    ): AppResult<Unit> {
        val group =
            groupDao.getById(groupId.value)
                ?: return validationErr("group", AppError.Validation.Reason.Required)
        val leaver =
            memberDao.getMember(groupId.value, userId.value)
                ?: return validationErr("member", AppError.Validation.Reason.Required)

        val now = clock.nowEpochMillis()
        val leaverWasAdmin = group.adminUserId == userId.value

        if (!leaverWasAdmin) {
            groupDao.applyLeave(
                leaverMemberId = leaver.id,
                groupId = groupId.value,
                reassignAdmin = false,
                newAdminUserId = null,
                newAdminMemberId = null,
                ts = now,
            )
            analytics?.capture(AnalyticsEvents.GROUP_LEFT, mapOf("group_id" to groupId.value))
            return AppResult.Ok(Unit)
        }

        // Admin leaving: longest-tenured remaining active member inherits, else group is abandoned.
        val activeMembers = memberDao.activeMembersByTenure(groupId.value)
        val snapshots =
            activeMembers.map {
                MemberSnapshot(userId = UserId(it.userId), joinedAt = it.joinedAt, isActive = true)
            }
        val nextAdminUserId = determineNextAdmin(userId, snapshots)
        val nextAdminMember = nextAdminUserId?.let { uid -> activeMembers.firstOrNull { it.userId == uid.value } }
        groupDao.applyLeave(
            leaverMemberId = leaver.id,
            groupId = groupId.value,
            reassignAdmin = true,
            newAdminUserId = nextAdminUserId?.value,
            newAdminMemberId = nextAdminMember?.id,
            ts = now,
        )
        analytics?.capture(AnalyticsEvents.GROUP_LEFT, mapOf("group_id" to groupId.value))
        return AppResult.Ok(Unit)
    }

    // --- Delete for everyone, undoable for 30 days ------------------------------------------------

    override fun observeDeletedGroups(userId: UserId): Flow<List<DeletedGroup>> =
        groupDao
            .observeDeletedGroupsForUser(userId.value, RecentlyDeleted.cutoff(clock.nowEpochMillis()))
            .map { rows -> rows.map { it.toDomain() } }

    override fun observeGroupIncludingDeleted(groupId: GroupId): Flow<Group?> =
        groupDao.observeByIdIncludingDeleted(groupId.value).map { it?.toDomain() }

    override suspend fun deleteImpact(groupId: GroupId): GroupDeleteImpact =
        GroupDeleteImpact(
            memberCount = groupDao.activeMemberCount(groupId.value),
            expenseCount = groupDao.liveExpenseCount(groupId.value),
            receiptCount = groupDao.liveReceiptCount(groupId.value),
            unsettledCount = shareDao?.ledger(groupId.value)?.unsettledPairs() ?: 0,
        )

    override suspend fun deleteGroup(
        groupId: GroupId,
        userId: UserId,
    ): AppResult<Unit> {
        groupDao.getById(groupId.value)
            ?: return validationErr("group", AppError.Validation.Reason.Required)
        // Deleting is a members-only action, same gate as every other write in the group. Checked here
        // rather than trusted from the UI, because this one erases five people's ledger at once.
        val me = memberDao.getMember(groupId.value, userId.value)
        if (me == null || me.status != MemberEntity.STATUS_ACTIVE) {
            return validationErr("member", AppError.Validation.Reason.Required)
        }
        // A no-op means someone else's delete already landed. Their tombstone is as good as ours and
        // re-stamping it would silently push the 30-day deadline out, so the second caller reports Ok:
        // the group is deleted, which is what they asked for.
        groupDao.softDelete(groupId.value, deletedBy = userId.value, ts = clock.nowEpochMillis())
        analytics?.capture(AnalyticsEvents.GROUP_DELETED, mapOf("group_id" to groupId.value))
        return AppResult.Ok(Unit)
    }

    override suspend fun restoreGroup(
        groupId: GroupId,
        userId: UserId,
    ): AppResult<Unit> {
        val group =
            groupDao.getById(groupId.value)
                ?: return validationErr("group", AppError.Validation.Reason.Required)
        val me = memberDao.getMember(groupId.value, userId.value)
        if (me == null || me.status != MemberEntity.STATUS_ACTIVE) {
            return validationErr("member", AppError.Validation.Reason.Required)
        }
        // Past the window there is nothing to restore: the server may already have purged the rows, so
        // clearing the tombstone would resurrect an empty shell of a group on this device alone and
        // push it back at a server that has no members to authorise it.
        val deletedAt = group.deletedAt
        if (deletedAt != null && deletedAt < RecentlyDeleted.cutoff(clock.nowEpochMillis())) {
            return AppError
                .Backend(status = null, code = "GROUP_PURGED", detail = "That group is past the 30 days and cannot be restored.")
                .asErr()
        }
        groupDao.restore(groupId.value, clock.nowEpochMillis())
        analytics?.capture(AnalyticsEvents.GROUP_RESTORED, mapOf("group_id" to groupId.value))
        return AppResult.Ok(Unit)
    }

    override suspend fun purgeExpiredDeletedGroups(): Int {
        val purge = groupPurgeDao ?: return 0
        val expired = groupDao.idsPurgeableBefore(RecentlyDeleted.cutoff(clock.nowEpochMillis()))
        if (expired.isEmpty()) return 0
        // NonCancellable: this is the one path that destroys data, and a purge interrupted between the
        // file deletes and the row deletes leaves orphaned bytes nothing indexes any more.
        return withContext(NonCancellable) {
            expired.forEach { id ->
                receiptFiles?.let { files -> purge.stagedReceiptPaths(id).forEach(files::delete) }
                purge.purgeGroup(id)
            }
            analytics?.capture(AnalyticsEvents.GROUPS_PURGED, mapOf("count" to expired.size))
            expired.size
        }
    }

    override suspend fun renameGroup(
        groupId: GroupId,
        name: String,
        emoji: String?,
    ): AppResult<Group> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return validationErr("name", AppError.Validation.Reason.Required)
        // Blank is a choice, not an omission: a group may have no emoji, so "" clears it and only a
        // null argument means "leave whatever is there".
        //
        // The custom-emoji tile is a plain text field (the system keyboard is the picker), so a whole
        // sentence can arrive here. Refuse rather than truncate: cutting a string at a fixed length
        // splits ZWJ sequences and variation selectors and stores a glyph nobody chose.
        val icon = emoji?.trim()
        if (icon != null && icon.length > MAX_EMOJI_LENGTH) {
            return validationErr("emoji", AppError.Validation.Reason.TooLong)
        }
        groupDao.updateNameAndEmoji(groupId.value, trimmed, icon, clock.nowEpochMillis())
        val updated =
            groupDao.getById(groupId.value)
                ?: return validationErr("group", AppError.Validation.Reason.Required)
        return updated.toDomain().asOk()
    }

    override suspend fun setBaseCurrency(
        groupId: GroupId,
        baseCurrency: String,
    ): AppResult<Group> {
        val code = baseCurrency.trim().uppercase()
        if (code.isEmpty()) return validationErr("baseCurrency", AppError.Validation.Reason.Required)
        groupDao.updateBaseCurrency(groupId.value, code, clock.nowEpochMillis())
        val updated =
            groupDao.getById(groupId.value)
                ?: return validationErr("group", AppError.Validation.Reason.Required)
        return updated.toDomain().asOk()
    }

    override suspend fun setArchived(
        groupId: GroupId,
        userId: UserId,
        archived: Boolean,
    ): AppResult<Unit> {
        val now = clock.nowEpochMillis()
        memberDao.setArchived(groupId.value, userId.value, archivedAt = if (archived) now else null, ts = now)
        return AppResult.Ok(Unit)
    }

    override suspend fun removeMember(
        groupId: GroupId,
        userId: UserId,
    ): AppResult<Unit> {
        memberDao.getMember(groupId.value, userId.value)
            ?: return validationErr("member", AppError.Validation.Reason.Required)
        memberDao.markLeftByUser(groupId.value, userId.value, clock.nowEpochMillis())
        return AppResult.Ok(Unit)
    }

    override suspend fun reconcilePlaceholder(
        groupId: GroupId,
        placeholderUserId: UserId,
        realUserId: UserId,
    ): AppResult<Unit> {
        if (placeholderUserId == realUserId) return validationErr("user", AppError.Validation.Reason.Malformed)
        val now = clock.nowEpochMillis()
        // The whole identity moves in ONE transaction — shares (folding collisions), settlements and their
        // allocations, the itemized claims/shares/participants, the parent expenses' causal split_version,
        // and finally the members row. See [PlaceholderMergeDao]: a half-applied merge is silently wrong
        // money across several people's balances, which is worse than a merge that didn't run.
        placeholderMergeDao.mergePlaceholder(groupId.value, placeholderUserId.value, realUserId.value, now)
        return AppResult.Ok(Unit)
    }

    override fun observeUnclaimedNames(
        groupId: GroupId,
        userId: UserId,
    ): Flow<List<UnclaimedName>> =
        claimAnswerDao.observeUnansweredNames(groupId.value, userId.value).map { rows ->
            rows.map { r ->
                UnclaimedName(
                    userId = UserId(r.userId),
                    displayName = r.displayName,
                    expenseCount = r.expenseCount,
                    owedSubunits = r.owedSubunits,
                    // Summing across currencies is meaningless, so a multi-currency name shows its count
                    // alone and the card drops the amount rather than printing a wrong one.
                    currency = r.currency.takeIf { r.currencyCount == 1 },
                    multiCurrency = r.currencyCount > 1,
                )
            }
        }

    override suspend fun answerNotMe(
        groupId: GroupId,
        placeholderUserIds: List<UserId>,
        userId: UserId,
    ): AppResult<Unit> {
        if (placeholderUserIds.isEmpty()) return AppResult.Ok(Unit)
        val now = clock.nowEpochMillis()
        // Deterministic id from (group, name, answerer): the same answer made twice — offline on two
        // devices, or a re-tap — is one row, on the client and on the server's unique key alike.
        val answered = claimAnswerDao.answersOf(groupId.value, userId.value).associateBy { it.placeholderUserId }
        claimAnswerDao.upsertAll(
            placeholderUserIds.distinct().map { ph ->
                val existing = answered[ph.value]
                PlaceholderClaimAnswerEntity(
                    id = existing?.id ?: "${groupId.value}__${ph.value}__${userId.value}",
                    groupId = groupId.value,
                    placeholderUserId = ph.value,
                    answeredByUserId = userId.value,
                    answeredAt = existing?.answeredAt ?: now,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                    rowVersion = (existing?.rowVersion ?: 0L) + 1,
                )
            },
        )
        analytics?.capture(AnalyticsEvents.PLACEHOLDER_NOT_ME, mapOf("group_id" to groupId.value))
        return AppResult.Ok(Unit)
    }

    override suspend fun claimPreview(
        groupId: GroupId,
        placeholderUserId: UserId,
        name: String,
    ): ClaimPreview {
        val owed =
            claimAnswerDao
                .owedLines(groupId.value, placeholderUserId.value)
                .map { ClaimLine(it.title, it.amountSubunits, it.currency) }
        val paid =
            claimAnswerDao
                .paidLines(groupId.value, placeholderUserId.value)
                .map { ClaimLine(it.title, it.amountSubunits, it.currency) }
        val currencies = (owed + paid).mapTo(HashSet()) { it.currency }
        return ClaimPreview(
            name = name,
            owed = owed,
            paid = paid,
            owedTotalSubunits = owed.sumOf { it.amountSubunits },
            // One total only makes sense in one currency; across several there is no number to print.
            currency = currencies.singleOrNull(),
        )
    }

    private fun validationErr(
        field: String,
        reason: AppError.Validation.Reason,
    ): AppResult<Nothing> = AppError.Validation(mapOf(field to reason)).asErr()

    private companion object {
        /** Room for a ZWJ family sequence with variation selectors and skin tones, not for a sentence. */
        const val MAX_EMOJI_LENGTH = 24
    }
}
