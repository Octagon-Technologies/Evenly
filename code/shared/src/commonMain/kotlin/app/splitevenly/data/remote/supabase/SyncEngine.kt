package app.splitevenly.data.remote.supabase

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import app.splitevenly.core.time.ServerClock
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.dao.RowSyncStateDao
import app.splitevenly.data.db.entity.BillParticipantEntity
import app.splitevenly.data.db.entity.CategoryEntity
import app.splitevenly.data.db.entity.CommentEntity
import app.splitevenly.data.db.entity.ConflictEntity
import app.splitevenly.data.db.entity.ExpenseBlockedUserEntity
import app.splitevenly.data.db.entity.ExpenseEditConflictEntity
import app.splitevenly.data.db.entity.ExpenseEntity
import app.splitevenly.data.db.entity.ExpenseItemEntity
import app.splitevenly.data.db.entity.ExpenseSyncStateEntity
import app.splitevenly.data.db.entity.GroupEntity
import app.splitevenly.data.db.entity.GroupSuggestionDismissalEntity
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.ItemClaimEntity
import app.splitevenly.data.db.entity.ItemShareEntity
import app.splitevenly.data.db.entity.MemberEntity
import app.splitevenly.data.db.entity.PaymentProofEntity
import app.splitevenly.data.db.entity.PendingItemEditEntity
import app.splitevenly.data.db.entity.PersonLinkEntity
import app.splitevenly.data.db.entity.PlaceholderClaimAnswerEntity
import app.splitevenly.data.db.entity.ReceiptEntity
import app.splitevenly.data.db.entity.RowSyncStateEntity
import app.splitevenly.domain.auth.CacheIssue
import app.splitevenly.data.db.entity.SettlementAllocationEntity
import app.splitevenly.data.db.entity.SettlementEntity
import app.splitevenly.data.db.entity.ShareEntity
import app.splitevenly.data.db.entity.SupersededNoticeEntity
import app.splitevenly.data.db.entity.UserBlockEntity
import app.splitevenly.data.db.entity.UserEntity
import app.splitevenly.data.db.entity.rowFingerprint
import app.splitevenly.data.repository.BillMaterializer
import app.splitevenly.domain.expense.SPLIT_MODE_ITEMIZED
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.exceptions.SupabaseEncodingException
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Count
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import app.splitevenly.data.repository.asKeptPayment
import app.splitevenly.data.repository.payerChangePaymentId
import kotlinx.serialization.SerializationException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Local-first sync (04 §6) between Room and Supabase Postgrest. The schema mirrors 1:1 (snake_case
 * columns ↔ the entities' `@ColumnInfo` names, handled by the client's snake_case serializer), so the
 * Room `@Entity` rows double as the wire DTOs — no separate mapping layer.
 *
 * MVP strategy is last-write-wins on the whole row set: [pull] fetches the signed-in user's groups and
 * everything under them into Room; [push] upserts the device's rows back up. This is intentionally
 * simple — field-level merge / an outbox / realtime deltas are later refinements. RLS on the server
 * scopes every read to the caller, so [pull] never needs to over-filter.
 */

@Serializable
private data class DismissalParams(
    @SerialName("p_row") val row: GroupSuggestionDismissalEntity,
)

/**
 * Parameters for the `merge_expense` RPC (Track F zone-aware merge). The snake_case serializer maps
 * `pExpense` → `p_expense` etc.; the nested entities serialize to snake_case columns (the same wire
 * shape as a table upsert). `pBaseSplitVersion` is the client's last server-confirmed split version.
 */
@Serializable
private data class MergeExpenseParams(
    @SerialName("p_expense") val pExpense: JsonObject,
    @SerialName("p_shares") val pShares: List<ShareEntity>,
    @SerialName("p_base_split_version") val pBaseSplitVersion: Long,
    @SerialName("p_actor") val pActor: String,
)

/**
 * Result of `merge_expense`. `status` is created / merged / superseded / deleted. The RPC always returns
 * the merged canonical [expense] (per-field-merged Zone 1 + resolved Zone-2 split) and its active
 * [shares], so the client adopts them directly — no re-pull. `superseded` additionally means the
 * device's split edit lost the causal guard (the server kept its advanced split; ours is logged) → we
 * adopt canonical and raise a one-sided notice.
 */
@Serializable
private data class MergeResult(
    val status: String,
    @SerialName("split_version") val splitVersion: Long? = null,
    val expense: ExpenseEntity? = null,
    val shares: List<ShareEntity> = emptyList(),
    @SerialName("kept_payments") val keptPayments: List<SettlementEntity>? = null,
)

/** `save_bill`'s arguments: one bill's unsent rows. Empty lists and a null expense send nothing for that part. */
@Serializable
private data class SaveBillParams(
    @SerialName("p_actor") val actor: String,
    @SerialName("p_expense_id") val expenseId: String,
    @SerialName("p_now") val now: Long,
    @SerialName("p_mint_link") val mintLink: Boolean,
    @SerialName("p_users") val users: List<UserEntity>,
    @SerialName("p_groups") val groups: List<GroupEntity>,
    @SerialName("p_members") val members: List<MemberEntity>,
    @SerialName("p_expense") val expense: JsonObject?,
    @SerialName("p_shares") val shares: List<ShareEntity>,
    @SerialName("p_base_split_version") val baseSplitVersion: Long,
    @SerialName("p_items") val items: List<ExpenseItemEntity>,
    @SerialName("p_claims") val claims: List<ItemClaimEntity>,
    @SerialName("p_item_shares") val itemShares: List<ItemShareEntity>,
    @SerialName("p_participants") val participants: List<BillParticipantEntity>,
)

@Serializable
private data class SaveBillResult(
    val expense: MergeResult? = null,
    val link: SavedBillLink? = null,
    val canonical: CanonicalBill? = null,
)

@Serializable
private data class CanonicalBill(
    val items: List<ExpenseItemEntity>,
    val claims: List<ItemClaimEntity>,
    val portions: List<ItemShareEntity>,
    val participants: List<BillParticipantEntity>,
)

@Serializable
private data class PaymentParams(
    @SerialName("p_payment") val payment: SettlementEntity,
    @SerialName("p_allocations") val allocations: List<SettlementAllocationEntity>,
)

@Serializable
private data class LeaveParams(
    @SerialName("p_group_id") val groupId: String,
    @SerialName("p_joined_at") val joinedAt: Long,
    @SerialName("p_groups") val groups: List<GroupEntity>,
    @SerialName("p_members") val members: List<MemberEntity>,
    @SerialName("p_now") val now: Long,
)

/** The bill's link as `save_bill` returns it: a live [token], or no token and the [revokedAt] of a link someone turned off. */
@Serializable
data class SavedBillLink(
    val token: String? = null,
    @SerialName("created_at") val createdAt: Long? = null,
    @SerialName("expires_at") val expiresAt: Long? = null,
    @SerialName("revoked_at") val revokedAt: Long? = null,
)

@OptIn(ExperimentalTime::class)
class SyncEngine(
    private val client: SupabaseClient,
    private val db: EvenlyDatabase,
    /** Shared with the UI so a list can tell "not pulled yet" from "genuinely empty". */
    val hydration: HydrationTracker = HydrationTracker(),
) {
    init {
        hydration.attachSyncer { syncNow(it) }
        hydration.attachPuller { pull(it) }
    }

    // Must encode a row exactly as the client's own serializer does (SupabaseClientFactory).
    @OptIn(ExperimentalSerializationApi::class)
    private val payloadJson =
        Json {
            namingStrategy = JsonNamingStrategy.SnakeCase
            encodeDefaults = true
        }

    // An itemized bill's shares are a LOCAL derived materialization of its synced items/claims, never
    // trusted from the server (its shares freeze at the last split edit). Re-derive on pull + push-adopt.
    private val billMaterializer =
        BillMaterializer(
            db.expenseDao(),
            db.expenseItemDao(),
            db.itemClaimDao(),
            db.itemShareDao(),
            db.shareDao(),
            db.billParticipantDao(),
        )

    // Serialize sync ops (#6): three independent triggers (debounced push, realtime pull, the 60s
    // syncNow) plus mirrorCurrentUser's syncNow can otherwise overlap. Two concurrent pushes send the
    // same split edit twice → the second sees a stale base and the device SUPERSEDES ITSELF (a junk audit
    // row + a false "your change was superseded" notice). The gate means at most one push/pull runs at a
    // time; it also gives #8's in-flight-edit guard a stable window (no second sync op racing). It is a
    // gate rather than a bare mutex because sign-out's cache wipe has to be fenced against operations
    // already queued on it — see [SyncGate], which is where that reasoning lives.
    private val gate = SyncGate()

    internal fun bindSession(matches: (String) -> Boolean) = gate.bindSession(matches)

    /** A round trip with no live session did not reach the server, so "refresh" must not report success. */
    private fun skipped(userId: String): AppResult<Unit> =
        if (gate.admits(userId)) AppResult.Ok(Unit) else AppResult.Err(AppError.Network(AppError.Network.Kind.Offline))

    /** Whether this device's rows are already recorded as [userId]'s. Reads only; see [prepareAccount]. */
    internal suspend fun ownsCache(userId: String): Boolean =
        db.rowSyncStateDao().forTable(CACHE_OWNER).singleOrNull()?.rowId == userId

    /** Authoritative member operations share the account fence and the sync lock with pull/push. */
    internal suspend fun <T> withAccountSync(userId: String, block: suspend () -> T): T? =
        gate.withSync(userId, block)

    internal suspend fun pushOwnProfileLocked(userId: String) {
        val states = db.rowSyncStateDao()
        val users = table<UserEntity>("users")
        users.send(states, users.dirty(states).filter { it.id == userId })
    }

    /**
     * The owner marker lives only in Room, beside the fingerprints it protects. A normal
     * sign-out already removes it. Losing the session or requesting deletion must retain it.
     * Admission, including an upgrade with no marker, runs before seeding even a profile.
     */
    internal suspend fun prepareAccount(
        incoming: String,
        restoredSession: Boolean,
        forgetCredentials: suspend () -> Unit,
    ): CacheIssue? = gate.changeAccount {
        db.useWriterConnection { writer ->
            writer.immediateTransaction {
                val states = db.rowSyncStateDao()
                val marker = CACHE_OWNER
                val owners = states.forTable(marker)
                check(owners.size <= 1)
                val previous = owners.singleOrNull()?.rowId
                if (previous == incoming) return@immediateTransaction null

                if (previous != null) {
                    if (countPendingLocalWrites(previous) != 0) return@immediateTransaction CacheIssue.PreviousAccount
                    forgetCredentials()
                    db.signOutWipeDao().wipeSignedOutAccount(previous)
                    hydration.forget(previous)
                } else if (!restoredSession) {
                    // Pre-marker installation with no restored identity. A peer's presence in
                    // users or members does not establish ownership of a prior unsent edit.
                    if (countPendingLocalWrites() != 0) return@immediateTransaction CacheIssue.UnattributedChanges
                    if (db.userDao().allForSync().isNotEmpty() || db.groupDao().allForSync().isNotEmpty() ||
                        db.expenseDao().allForSync().isNotEmpty()
                    ) {
                        forgetCredentials()
                        db.signOutWipeDao().wipeSignedOutAccount("")
                    }
                }
                states.upsertAll(listOf(RowSyncStateEntity(marker, incoming, 0)))
                null
            }
        }
    }

    private val _health = MutableStateFlow(SyncHealth())

    /**
     * Observable outcome of the last push and the last pull, tracked separately. `SyncManager` swallows
     * results on purpose, so without this a permanently-failing sync is invisible — which is what made
     * every other sync defect undiagnosable in production. Read from Settings / a debug screen.
     */
    val health: StateFlow<SyncHealth> = _health.asStateFlow()

    /**
     * Fold one round-trip's outcome into [channel]'s half of [health].
     *
     * The channel argument is the fix for S3, not decoration: push and pull are driven by two
     * independent loops and fail independently, so a single shared counter let every successful pull
     * erase a push that had been failing forever. See [SyncHealth].
     */
    private fun recordHealth(
        channel: SyncChannel,
        result: AppResult<Unit>,
    ): AppResult<Unit> {
        _health.value = _health.value.record(channel, result, Clock.System.nowEpochMillis())
        return result
    }

    /**
     * One synced table's push contract: where its rows come from, how a row is identified, and how a
     * batch goes up. [push] and [countPendingLocalWrites] walk the *same* list of these, which is what
     * makes "clean here means precisely `push` would send nothing" true by construction rather than by
     * two hand-maintained lists agreeing (S9). [T] never escapes, so the list can be heterogeneous.
     */
    private class SyncTable<T : Any>(
        val name: String,
        private val rows: suspend () -> List<T>,
        private val id: (T) -> String,
        private val upsert: suspend (List<T>) -> Unit,
    ) {
        /** Rows whose content differs from the fingerprint recorded at their last successful sync. */
        suspend fun dirty(states: RowSyncStateDao): List<T> {
            val all = rows()
            if (all.isEmpty()) return emptyList()
            val synced = states.forTable(name).associate { it.rowId to it.syncedHash }
            return all.filter { synced[id(it)] != rowFingerprint(it) }
        }

        suspend fun countDirty(states: RowSyncStateDao): Int = dirty(states).size

        /** Upsert + re-fingerprint only the rows whose content actually changed since the last sync. */
        suspend fun push(states: RowSyncStateDao) = send(states, dirty(states))

        suspend fun send(states: RowSyncStateDao, outgoing: List<T>) {
            if (outgoing.isEmpty()) return
            try {
                upsert(outgoing)
                markSynced(states, outgoing)
            } catch (e: RestException) {
                if (outgoing.size <= 1 || e.statusCode !in listOf(400, 403, 409, 422)) throw e
                var first: RestException? = null
                for (part in outgoing.chunked((outgoing.size + 1) / 2)) {
                    try {
                        send(states, part)
                    } catch (refused: RestException) {
                        if (first == null) first = refused
                    }
                }
                first?.let { throw it }
            }
        }

        /** Record [sent] as the server's copy. A row edited since it was read keeps a different fingerprint, so it stays dirty. */
        suspend fun markSynced(
            states: RowSyncStateDao,
            sent: List<T>,
        ) {
            if (sent.isNotEmpty()) states.upsertAll(sent.map { RowSyncStateEntity(name, id(it), rowFingerprint(it)) })
        }

    }

    /**
     * Every table [push] sends as a plain dirty-row upsert — i.e. [SYNCED_TABLES] minus `expenses`,
     * which goes through the `merge_expense` RPC instead and is sequenced explicitly in [push].
     *
     * Server-owned tables are deliberately absent and must stay absent. `shares` is absent too: a
     * bill's shares are a local derived materialization and a normal expense's ride with
     * `merge_expense`, so there is nothing here to send.
     */
    private val upsertTables: List<SyncTable<*>> =
        listOf(
            SyncTable("users", { db.userDao().allForSync() }, { it.id }, { upsertAll("users", it) }),
            SyncTable("groups", { db.groupDao().allForSync() }, { it.id }, { upsertAll("groups", it) }),
            SyncTable(
                "members",
                { db.memberDao().allForSync() },
                { it.id },
                { upsertAll("members", it) },
            ),
            SyncTable("settlements", { db.settlementDao().allForSync() }, { it.id }, { upsertAll("settlements", it) }),
            SyncTable("settlement_allocations", { db.settlementDao().allAllocationsForSync() }, {
                it.id
            }, { upsertAll("settlement_allocations", it) }),
            SyncTable("conflicts", { db.conflictDao().allForSync() }, { it.id }, { upsertAll("conflicts", it) }),
            SyncTable("expense_edit_conflicts", { db.expenseEditConflictDao().allForSync() }, {
                it.id
            }, { upsertAll("expense_edit_conflicts", it) }),
            SyncTable("comments", { db.commentDao().allForSync() }, { it.id }, { upsertAll("comments", it) }),
            SyncTable("expense_blocked_users", { db.expenseBlockedUserDao().allForSync() }, {
                it.id
            }, { upsertAll("expense_blocked_users", it) }),
            SyncTable("receipts", { db.receiptDao().allForSync() }, { it.id }, { upsertAll("receipts", it) }),
            SyncTable("payment_proofs", { db.paymentProofDao().allForSync() }, { it.id }, { upsertAll("payment_proofs", it) }),
            SyncTable("categories", { db.categoryDao().allForSync() }, { it.id }, { upsertAll("categories", it) }),
            SyncTable("expense_history", { db.historyEventDao().allForSync() }, {
                it.id
            }, { upsertAll("expense_history", it) }),
            SyncTable("expense_items", { db.expenseItemDao().allForSync() }, {
                it.id
            }, { upsertAll("expense_items", it) }),
            SyncTable("item_claims", { db.itemClaimDao().allForSync() }, { it.id }, { upsertAll("item_claims", it) }),
            SyncTable("item_shares", { db.itemShareDao().allForSync() }, { it.id }, { upsertAll("item_shares", it) }),
            SyncTable("bill_participants", { db.billParticipantDao().allForSync() }, {
                it.id
            }, { upsertAll("bill_participants", it) }),
            // Only the decision half ever originates here — the proposals arrive from the web.
            SyncTable("pending_item_edits", { db.pendingItemEditDao().allForSync() }, {
                it.id
            }, { upsertAll("pending_item_edits", it) }),
            // No custom merge: the unique (group, name, answerer) key makes a re-insert idempotent, which
            // is what makes an offline "No" harmless if it ends up sent twice.
            SyncTable("placeholder_claim_answers", { db.placeholderClaimAnswerDao().allForSync() }, {
                it.id
            }, { upsertAll("placeholder_claim_answers", it) }),
            // People tab name links: owner-scoped (RLS `owner_user_id = auth.uid()`), so only the owner's own
            // rows ever exist locally and a plain upsert is enough.
            SyncTable("person_links", { db.personLinkDao().allForSync() }, { it.id }, { upsertAll("person_links", it) }),
            // Home "make a group" card answers: owner-scoped exactly like person_links.
            SyncTable("group_suggestion_dismissals", { db.groupSuggestionDismissalDao().allForSync() }, {
                it.id
            }, { rows ->
                rows.forEach { client.postgrest.rpc("save_group_suggestion_dismissal", DismissalParams(it)) }
            }),
            // Blocked people: owner-scoped, and the id is fixed by the pair, so a plain upsert converges.
            SyncTable("user_blocks", { db.userBlockDao().allForSync() }, { it.id }, { upsertAll("user_blocks", it) }),
        )

    init {
        // The one thing a human can still get wrong here, turned into a crash on the next launch rather
        // than an unbounded sync delay nothing tests (S9). SYNCED_TABLES is what SyncManager watches for
        // local writes; a table pushed but not listed simply never triggers a prompt push.
        val declared = SYNCED_TABLES.toSet()
        val actual = upsertTables.mapTo(HashSet()) { it.name } + EXPENSES_TABLE
        check(declared == actual) {
            "SYNCED_TABLES is out of step with push(): missing ${actual - declared}, stale ${declared - actual}"
        }
    }

    /**
     * Pull the signed-in user's data into Room (server → local). Best-effort: errors are returned.
     *
     * Returns `Ok` without doing anything when sync is closed for [userId] (sign-out is wiping this
     * account's cache) — see [SyncGate]. That is neither a success nor a failure, so it is not recorded
     * as either.
     */
    suspend fun pull(userId: String): AppResult<Unit> =
        gate.withSync(userId) {
            hydration.pullStarted(userId)
            var hydratedGroupIds = emptySet<String>()
            recordHealth(
                SyncChannel.Pull,
                runCatchingSync {
                    // 1. The user's memberships give the set of groups to hydrate — but only the ACTIVE
                    //    ones. A soft-leave keeps the `members` row on purpose (historical shares still
                    //    have to resolve to a name), and taking group ids from the unfiltered set meant a
                    //    member who left kept hydrating that group's expenses, settlements, receipts and
                    //    the other members' payment handles onto their phone forever, and kept offering
                    //    those rows back up on every push. Leaving a group has to end the relationship on
                    //    the device too, not just in the UI that hides it.
                    val myMemberships = selectIn<MemberEntity>("members", "user_id", listOf(userId))
                    val groupIds = activeGroupIds(myMemberships)
                    if (groupIds.isEmpty()) {
                        // Land our own membership rows (including the LEFT ones) through the same
                        // last-write-wins guard as everything else — a blind upsert here would let a
                        // stale still-ACTIVE server row un-leave a group this device just left.
                        land("members", myMemberships, db.memberDao().allForSync(), { it.id }, { it.updatedAt }) {
                            db.memberDao().upsertAll(it)
                        }
                        // Still hydrate the caller's OWN users row — a membership-less account (fresh sign-in on a new
                        // device) otherwise never pulls its real profile, so the "You" default mirrorCurrentUser seeded
                        // would stand and then push over the server's real name/handles/prefs (P0 #4).
                        val me = selectIn<UserEntity>("users", "id", listOf(userId))
                        land("users", me, db.userDao().allForSync(), { it.id }, { it.updatedAt }) { db.userDao().upsertAll(it) }
                        return@runCatchingSync
                    }

                    // 2. Everything under those groups, fetched in parallel before anything touches Room.
                    val ledger = fetchLedger(userId, groupIds)
                    val groups = ledger.groups
                    val members = ledger.members
                    val expenses = ledger.expenses
                    val shares = ledger.shares
                    val settlements = ledger.settlements
                    val allocations = ledger.allocations
                    val categories = ledger.categories
                    val conflicts = ledger.conflicts
                    val claimAnswers = ledger.claimAnswers
                    val personLinks = ledger.personLinks
                    val dismissals = ledger.dismissals
                    val userBlocks = ledger.userBlocks
                    val editConflicts = ledger.editConflicts
                    val comments = ledger.comments
                    val blockedUsers = ledger.blockedUsers
                    val receipts = ledger.receipts
                    val paymentProofs = ledger.paymentProofs
                    val history = ledger.history
                    val expenseItems = ledger.expenseItems
                    val itemClaims = ledger.itemClaims
                    val itemShares = ledger.itemShares
                    val billParticipants = ledger.billParticipants
                    val pendingItemEdits = ledger.pendingItemEdits
                    val users = ledger.users

                    // 3. Land them in Room (parents before children isn't required — there are no FK constraints).
                    //    Every synced table that carries updated_at gets a last-write-wins guard (Rule 5): never let an
                    //    incoming server row overwrite a *newer* local one. Without it, a pull that races ahead of our
                    //    own push reverts a just-made local edit. Live vectors:
                    //      • Financial: a just-recorded settle snaps back to its pre-payment value — the "first settle
                    //        does nothing, second sticks" bug.
                    //      • Identity/roster: a claimed/soft-left placeholder member (reconcile or claim-on-join stamps
                    //        status='LEFT' + placeholder_claim_completed_at) gets RESURRECTED by the still-ACTIVE stale
                    //        server row, and a Settings display-name rename gets REVERTED — both before our push lands.
                    //      • Soft-deleted comments/receipts likewise un-delete if a stale ACTIVE server row wins.
                    //    Every local mutation bumps updated_at, so compare it and keep the local row when it's strictly
                    //    newer. conflicts/expense_history are exempt: they have no updated_at — a conflict is a sync
                    //    artifact keyed on resolved_at, and expense_history is an append-only event feed (re-pull is
                    //    idempotent), so neither has a "newer local edit" to clobber.
                    land("users", users, db.userDao().allForSync(), { it.id }, { it.updatedAt }) { db.userDao().upsertAll(it) }
                    land("groups", groups, db.groupDao().allForSync(), { it.id }, { it.updatedAt }) { db.groupDao().upsertAll(it) }
                    // Our own LEFT rows ride along with the active groups' rosters: they no longer decide
                    // what gets hydrated, but they still have to exist locally or a left group's
                    // historical shares lose the name they resolve through.
                    val allMembers = (members + myMemberships).distinctBy { it.id }
                    land("members", allMembers, db.memberDao().allForSync(), { it.id }, { it.updatedAt }) {
                        db.memberDao().upsertAll(it)
                    }
                    // Expenses additionally respect the optimistic-concurrency tracker: never let a pull overwrite a
                    // locally-DIRTY expense (one with an unsynced edit, i.e. local row_version != its synced base).
                    // That edit belongs to the next commit_expense CAS — pull clobbering it would be the silent loss
                    // we're eliminating. Non-dirty expenses are seeded so the next push CASes against the right base.
                    val syncState = db.expenseSyncStateDao().all().associate { it.expenseId to it.syncedVersion }
                    val localExpenses = db.expenseDao().allForSync()
                    val dirtyExpenseIds =
                        localExpenses
                            .filter { syncState[it.id] != null && syncState[it.id] != it.rowVersion }
                            .mapTo(HashSet()) { it.id }
                    val freshExpenses =
                        keepNewer(expenses, localExpenses, { it.id }, { it.updatedAt }, trustHorizon())
                            .filter { it.id !in dirtyExpenseIds }
                    if (freshExpenses.isNotEmpty()) db.expenseDao().upsertAll(freshExpenses)
                    val seedStates =
                        expenses
                            .filter { it.id !in dirtyExpenseIds }
                            .map { ExpenseSyncStateEntity(it.id, it.rowVersion, it.splitVersion) }
                    if (seedStates.isNotEmpty()) db.expenseSyncStateDao().upsertAll(seedStates)
                    // A bill's shares are a local derived materialization (rematerialized below), NOT server truth —
                    // the server's copy freezes at the last split edit. Never adopt them on pull, or a stale/empty
                    // server set would clobber the correct derived rows (P0 #3). Normal-expense shares still ride here.
                    val itemizedExpenseIds =
                        (expenses.asSequence() + localExpenses.asSequence())
                            .filter { it.splitMode == SPLIT_MODE_ITEMIZED }
                            .mapTo(HashSet()) { it.id }
                    val freshShares =
                        keepNewer(shares, db.shareDao().allForSync(), { it.id }, { it.updatedAt }, trustHorizon())
                            .filterNot { it.expenseId in itemizedExpenseIds }
                    if (freshShares.isNotEmpty()) db.shareDao().upsertAll(freshShares) // shares ride with expenses; no independent push to track
                    landPayments(settlements, allocations)
                    land("comments", comments, db.commentDao().allForSync(), { it.id }, { it.updatedAt }) { db.commentDao().upsertAll(it) }
                    land("expense_blocked_users", blockedUsers, db.expenseBlockedUserDao().allForSync(), {
                        it.id
                    }, { it.updatedAt }) { db.expenseBlockedUserDao().upsertAll(it) }
                    land("receipts", receipts, db.receiptDao().allForSync(), { it.id }, { it.updatedAt }) { db.receiptDao().upsertAll(it) }
                    land("payment_proofs", paymentProofs, db.paymentProofDao().allForSync(), { it.id }, {
                        it.updatedAt
                    }) { db.paymentProofDao().upsertAll(it) }
                    land(
                        "categories",
                        categories,
                        db.categoryDao().allForSync(),
                        { it.id },
                        { it.updatedAt },
                    ) { db.categoryDao().upsertAll(it) }
                    // Bill items + claims carry updated_at → last-write-wins guard (Rule 5). Claims are partitioned by
                    // user, so the guard simply keeps each side's own newest claim; no cross-user clobber is possible.
                    val freshItems =
                        land(
                            "expense_items",
                            expenseItems,
                            db.expenseItemDao().allForSync(),
                            { it.id },
                            { it.updatedAt },
                        ) { db.expenseItemDao().upsertAll(it) }
                    val freshClaims =
                        land(
                            "item_claims",
                            itemClaims,
                            db.itemClaimDao().allForSync(),
                            { it.id },
                            { it.updatedAt },
                        ) { db.itemClaimDao().upsertAll(it) }
                    val freshItemShares =
                        land(
                            "item_shares",
                            itemShares,
                            db.itemShareDao().allForSync(),
                            { it.id },
                            { it.updatedAt },
                        ) { db.itemShareDao().upsertAll(it) }
                    val freshParticipants =
                        land("bill_participants", billParticipants, db.billParticipantDao().allForSync(), {
                            it.id
                        }, { it.updatedAt }) { db.billParticipantDao().upsertAll(it) }
                    // Pending edits carry updated_at, so the same last-write-wins guard applies: a stale server copy
                    // must not un-decide a verdict this device just stamped and hasn't pushed yet.
                    land("pending_item_edits", pendingItemEdits, db.pendingItemEditDao().allForSync(), {
                        it.id
                    }, { it.updatedAt }) { db.pendingItemEditDao().upsertAll(it) }
                    land("placeholder_claim_answers", claimAnswers, db.placeholderClaimAnswerDao().allForSync(), {
                        it.id
                    }, { it.updatedAt }) { db.placeholderClaimAnswerDao().upsertAll(it) }
                    land("person_links", personLinks, db.personLinkDao().allForSync(), { it.id }, { it.updatedAt }) {
                        db.personLinkDao().upsertAll(it)
                    }
                    val dismissalDao = db.groupSuggestionDismissalDao()
                    for (remote in dismissals) {
                        val local = dismissalDao.find(remote.ownerUserId, remote.peopleKey)
                        if (local != null && local.id != remote.id) dismissalDao.adoptCanonicalId(local.id, remote.id)
                    }
                    land("group_suggestion_dismissals", dismissals, dismissalDao.allForSync(), {
                        it.id
                    }, { it.updatedAt }) { dismissalDao.upsertAll(it) }
                    land("user_blocks", userBlocks, db.userBlockDao().allForSync(), { it.id }, { it.updatedAt }) {
                        db.userBlockDao().upsertAll(it)
                    }

                    // conflicts / edit-conflicts have no updated_at, but a blind upsert on pull can REVERT a just-made
                    // local resolution (#10): a racing pull (600ms debounce, ahead of the 1.2s push) overwrites our
                    // resolved row with the server's still-unresolved copy, then stampSynced marks it clean — so the
                    // resolution never pushes and the card resurrects. Resolution is monotonic (resolved_at, once set,
                    // never clears), so drop any incoming row still unresolved that we've already resolved locally.
                    val localResolvedConflicts =
                        db
                            .conflictDao()
                            .allForSync()
                            .filter { it.resolvedAt != null }
                            .mapTo(HashSet()) { it.id }
                    val freshConflicts = conflicts.filterNot { it.resolvedAt == null && it.id in localResolvedConflicts }
                    if (freshConflicts.isNotEmpty()) {
                        db.conflictDao().upsertAll(freshConflicts)
                        stampSynced("conflicts", freshConflicts) { it.id }
                    }
                    val localResolvedEditConflicts =
                        db
                            .expenseEditConflictDao()
                            .allForSync()
                            .filter { it.resolvedAt != null }
                            .mapTo(HashSet()) { it.id }
                    val freshEditConflicts = editConflicts.filterNot { it.resolvedAt == null && it.id in localResolvedEditConflicts }
                    if (freshEditConflicts.isNotEmpty()) {
                        db.expenseEditConflictDao().upsertAll(freshEditConflicts)
                        stampSynced("expense_edit_conflicts", freshEditConflicts) { it.id }
                    }
                    // expense_history has no updated_at and is an append-only event feed — blind upsert is correct.
                    if (history.isNotEmpty()) {
                        db.historyEventDao().upsertAll(history)
                        stampSynced("expense_history", history) { it.id }
                    }

                    // Re-derive every itemized bill's shares from the freshly-pulled items/claims so a non-writing
                    // participant / fresh device converges on the correct shares (P0 #3). Runs LAST — it's the sole
                    // writer of bill shares (they're excluded from the shares upsert above). Gated on bill-source
                    // changes so an unrelated pull doesn't sweep every bill; the materialize itself is a no-op when a
                    // share's owed is unchanged, so the sweep is cheap.
                    val billSourcesChanged =
                        freshExpenses.isNotEmpty() || freshItems.isNotEmpty() ||
                            freshClaims.isNotEmpty() || freshItemShares.isNotEmpty() || freshParticipants.isNotEmpty()
                    if (billSourcesChanged || shares.any { it.expenseId in itemizedExpenseIds } || allocations.isNotEmpty()) {
                        billMaterializer.rematerializeGroups(groupIds, Clock.System.nowEpochMillis(), shares)
                    }
                    val knownUsers = users.mapTo(HashSet()) { it.id }
                    val completeRosters = members.filter { it.status == MemberEntity.STATUS_ACTIVE }.groupBy { it.groupId }
                    hydratedGroupIds = groups.filter { group ->
                        val roster = completeRosters[group.id].orEmpty()
                        roster.any { it.userId == userId } && roster.all { it.userId in knownUsers }
                    }.mapTo(HashSet()) { it.id }
                },
            ).also { hydration.pullFinished(userId, it, hydratedGroupIds) }
        } ?: skipped(userId)

    /** A void wins in either direction, even when an older device has the later clock. */
    private suspend fun landPayments(
        remote: List<SettlementEntity>,
        allocations: List<SettlementAllocationEntity>,
    ) {
        db.useWriterConnection { writer ->
            writer.immediateTransaction {
                val dao = db.settlementDao()
                val local = dao.allForSync()
                val voided = local.filter { it.deletedAt != null }.mapTo(mutableSetOf()) { it.id }
                val fresh = keepNewer(
                    remote.filter { it.deletedAt == null && it.id !in voided }, local,
                    { it.id }, { it.updatedAt }, trustHorizon(),
                ) + remote.filter { it.deletedAt != null }
                if (fresh.isNotEmpty()) {
                    dao.upsertAll(fresh)
                    stampSynced("settlements", fresh) { it.id }
                }
                if (allocations.isNotEmpty()) {
                    dao.upsertAllocations(allocations)
                    stampSynced("settlement_allocations", allocations) { it.id }
                }
            }
        }
    }

    /**
     * The newest `updated_at` this pull is willing to believe — see [keepNewer].
     *
     * Reads the raw device clock rather than [nowEpochMillis], which is already clamped *down* to this
     * same horizon: clamping the horizon by itself would make it drift below the timestamps our own
     * writes are allowed to carry.
     */
    @OptIn(ExperimentalTime::class)
    private fun trustHorizon(): Long = ServerClock.trustHorizonMillis(Clock.System.now().toEpochMilliseconds())

    /** Record each row's current fingerprint as synced, so [push] won't re-upload it unchanged. */
    private suspend fun <T : Any> stampSynced(
        table: String,
        rows: List<T>,
        id: (T) -> String,
    ) {
        db.rowSyncStateDao().upsertAll(rows.map { RowSyncStateEntity(table, id(it), rowFingerprint(it)) })
    }

    /**
     * The ordinary landing for a synced table: drop incoming rows the local DB has *newer* ([keepNewer],
     * Rule 5), write the rest, and fingerprint them as synced. Returns what was actually landed.
     *
     * Extracted because [pull] does this a dozen times and inlining it there put the generated `pull`
     * over the JVM's 64KB per-method ceiling. The tables with their own rules (expenses' dirty guard,
     * a bill's derived shares, the no-`updated_at` append-only feeds) stay written out in [pull].
     */
    private suspend fun <T : Any> land(
        table: String,
        incoming: List<T>,
        local: List<T>,
        id: (T) -> String,
        updatedAt: (T) -> Long,
        upsert: suspend (List<T>) -> Unit,
    ): List<T> {
        val fresh = keepNewer(incoming, local, id, updatedAt, trustHorizon())
        if (fresh.isNotEmpty()) {
            upsert(fresh)
            stampSynced(table, fresh, id)
        }
        return fresh
    }

    /**
     * Push the device's local rows up (local → server). Only rows whose content actually changed
     * since the last successful push or pull go out (SyncTable.dirty — see [RowSyncStateEntity]); this
     * used to be a blind full-table re-upsert of every local row on every trigger (each local edit +
     * a 60s fallback tick, forever), which re-wrote unchanged rows over and over and was the actual
     * driver of Realtime-message-quota overage (every write, changed or not, fans out to every
     * connected client). EXPENSES (and their shares) still go through the [pushExpense]
     * optimistic-concurrency RPC instead, so a stale edit is parked rather than silently clobbering.
     * [actorUserId] is the conflict's actor.
     */
    suspend fun push(actorUserId: String): AppResult<Unit> =
        gate.withSync(actorUserId) {
            // Per-table isolation (#5): one table's push failing must NOT stop the tables sequenced after it.
            // A single wedged table (e.g. a unique-index 23505 from concurrent same-slot writes — now also
            // prevented by deterministic ids) otherwise blocks every later table forever, surfacing only as a
            // generic "unreachable". Each step is caught independently; a failed row stays dirty and retries
            // next cycle. We still report the FIRST failure so the round-trip isn't reported as fully clean.
            var firstError: Throwable? = null

            suspend fun step(block: suspend () -> Unit) {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (firstError == null) firstError = e
                }
            }

            step { pushPending(actorUserId, ::step) { firstError == null } }
            recordHealth(
                SyncChannel.Push,
                firstError.let { if (it == null) AppResult.Ok(Unit) else AppResult.Err(classifySyncError(it)) },
            )
        } ?: skipped(actorUserId)

    private suspend fun pushPending(
        actorUserId: String,
        step: suspend (suspend () -> Unit) -> Unit,
        healthy: () -> Boolean,
    ) {
        val states = db.rowSyncStateDao()
        val members = table<MemberEntity>("members")
        val dirtyMembers = members.dirty(states)
        val (own, peers) = dirtyMembers.partition { it.userId == actorUserId }
        val (departures, active) = own.partition { it.status == MemberEntity.STATUS_LEFT }
        // Keep our membership active through the last write. A rejected write leaves the
        // departure dirty, so the next sync can retry while access still exists.
        val departing = departures.mapTo(mutableSetOf()) { it.groupId }
        val groups = table<GroupEntity>("groups")
        val (handoffs, regularGroups) = groups.dirty(states).partition { it.id in departing }
        val (promotions, regularPeers) = peers.partition { it.groupId in departing && it.isAdmin }
        step { members.send(states, active) }
        step { members.send(states, regularPeers) }
        step { table<UserEntity>("users").push(states) }
        step { groups.send(states, regularGroups) }

        val billIds = mutableSetOf<String>()
        val expenseStates = db.expenseSyncStateDao().all().associateBy { it.expenseId }
        for (e in db.expenseDao().allForSync()) {
            val base = expenseStates[e.id]
            if (base?.syncedVersion == e.rowVersion) continue
            if (e.splitMode == SPLIT_MODE_ITEMIZED) billIds += e.id else step { pushExpense(e, base, actorUserId) }
        }
        table<ExpenseItemEntity>("expense_items").dirty(states).mapTo(billIds) { it.expenseId }
        table<ItemClaimEntity>("item_claims").dirty(states).mapTo(billIds) { it.expenseId }
        table<ItemShareEntity>("item_shares").dirty(states).mapTo(billIds) { it.expenseId }
        table<BillParticipantEntity>("bill_participants").dirty(states).mapTo(billIds) { it.expenseId }
        for (id in billIds) step { saveBillLocked(id, actorUserId, false, Clock.System.nowEpochMillis()) }

        val headers = table<SettlementEntity>("settlements")
        val credits = table<SettlementAllocationEntity>("settlement_allocations")
        val payments = headers.dirty(states)
        val dirtyCredits = credits.dirty(states).groupBy { it.settlementId }
        val known = states.forTable("settlements").mapTo(mutableSetOf()) { it.rowId }
        val submitted = payments.mapTo(mutableSetOf()) { it.id }
        val failedChains = mutableSetOf<String>()
        // A replacement voids its predecessor in the server transaction. Do not separately
        // void the predecessor if the replacement could not be committed.
        for (payment in payments.sortedBy { it.deletedAt != null }) {
            val chain = payment.originalSettlementId ?: payment.id
            if (chain in failedChains) continue
            step {
                failedChains += chain
                val allocations = db.settlementDao().allocationsForSettlement(payment.id)
                if (payment.deletedAt == null && (payment.id !in known || dirtyCredits.containsKey(payment.id))) {
                    check(allocations.isNotEmpty() || payment.extraSubunits > 0L) { "Payment missing allocations" }
                    client.postgrest.rpc("save_payment", PaymentParams(payment, allocations))
                    credits.markSynced(states, allocations)
                } else {
                    // Existing history can be reassigned by a verified placeholder merge.
                    headers.send(states, listOf(payment))
                    credits.send(states, dirtyCredits[payment.id].orEmpty())
                }
                headers.markSynced(states, listOf(payment))
                failedChains -= chain
            }
        }
        for ((id, rows) in dirtyCredits) if (id !in submitted) step { credits.send(states, rows) }
        val bundled = setOf("settlements", "settlement_allocations", "expense_items", "item_claims",
            "item_shares", "bill_participants")
        for (table in upsertTables) if (table.name !in ROSTER_TABLES && table.name !in bundled) step { table.push(states) }
        if (healthy() && departures.isNotEmpty()) {
            // Refuse a leave when another local edit arrived during this push.
            val changed = db.expenseSyncStateDao().all().associateBy { it.expenseId }
            if (db.expenseDao().allForSync().none { changed[it.id]?.syncedVersion != it.rowVersion } &&
                groups.dirty(states).toSet() == handoffs.toSet() &&
                members.dirty(states).toSet() == (departures + promotions).toSet() &&
                upsertTables.filter { it !== members && it !== groups }.all { it.countDirty(states) == 0 }
            ) {
                for (row in departures) step {
                    if (db.receiptUploadDao().all().none { it.groupId == row.groupId && it.uploadedBy == actorUserId }) {
                        val group = handoffs.filter { it.id == row.groupId }
                        val successors = promotions.filter { it.groupId == row.groupId }
                        val args = LeaveParams(row.groupId, row.joinedAt, group, successors, row.leftAt ?: row.updatedAt)
                        client.postgrest.rpc("leave_group", args)
                        db.useWriterConnection { writer ->
                            writer.immediateTransaction {
                                groups.markSynced(states, group)
                                members.markSynced(states, successors + row)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Close sync for [userId] and run [block] — sign-out's cache wipe, and the pending-writes count that
     * authorises it — with the sync lock held, so nothing already queued can re-land the departing
     * account's rows into the cache [block] just emptied. The reasoning lives on [SyncGate].
     */
    suspend fun <T> closeForSignOut(
        userId: String,
        block: suspend () -> T,
    ): T = gate.closeForSignOut(userId) {
        // Upload completion publishes a synced receipt before removing its queue row.
        // Count and clear against one writer snapshot so neither side of that move can disappear.
        db.useWriterConnection { writer -> writer.immediateTransaction { block() } }
    }

    /** Reopen sync for [userId] — sign-out aborted, or the same account signed back in. */
    fun reopenSync(userId: String) = gate.reopen(userId)

    /**
     * How many local rows have NOT reached the server yet.
     *
     * Sign-out asks this before wiping the device's cache (#24): rows that never made it up are real
     * user data, and wiping them is a silent loss (`data/AGENTS.md` Rule 1). Zero here means the cache
     * is a pure mirror of the server and can be dropped safely.
     *
     * Walks exactly the [upsertTables] list [push] walks, plus expenses' own `expense_sync_state`
     * version check, so "clean" here means precisely "[push] would send nothing" — by construction now,
     * rather than because two hand-maintained lists happened to agree.
     */
    suspend fun countPendingLocalWrites(owner: String? = null): Int {
        val states = db.rowSyncStateDao()
        val expenseStates = db.expenseSyncStateDao().all().associateBy { it.expenseId }
        var pending = db.expenseDao().allForSync().count { expenseStates[it.id]?.syncedVersion != it.rowVersion }
        for (table in upsertTables) pending += table.countDirty(states)
        pending += db.receiptUploadDao().all().count { owner == null || it.uploadedBy == owner }
        pending += db.feedbackOutboxDao().pending().count { it.ownerUserId != null && (owner == null || it.ownerUserId == owner) }
        return pending
    }

    /**
     * Push each dirty expense through the server's `merge_expense` (Track F). The whole expense + its
     * active shares are sent as one unit with the `base_split_version` we last saw confirmed. The RPC
     * merges Zone 1 (title/notes/category/date) per-field by newest timestamp and guards Zone 2 (the
     * money value) by a causal `split_version`, then returns the merged canonical expense + shares:
     *  - **created / merged / deleted** → adopt the canonical directly (both versions confirmed).
     *  - **superseded** → our split edit was causally stale; the server kept its advanced split and
     *    logged ours. We adopt the canonical (reverting our split) and drop a one-sided "your change was
     *    superseded — review?" notice for THIS user only. No two-sided conflict card is ever created.
     * Adopting from the RPC payload means no re-pull — the returned row already reflects the merge.
     */
    private suspend fun pushExpense(e: ExpenseEntity, st: ExpenseSyncStateEntity?, actorUserId: String) {
        val baseSplit = baseSplitFor(e, st)
        val shares = if (e.deletedAt != null) emptyList() else db.shareDao().getByExpense(e.id)
        val result = client.postgrest
            .rpc("merge_expense", MergeExpenseParams(expensePayload(e), shares, baseSplit, actorUserId))
            .decodeAs<MergeResult>()
        adoptMerge(e, e.rowVersion, baseSplit, result)
    }

    /**
     * [e] as the server reads it, plus the payments its payer or currency change removes. They travel inside
     * the expense because the server must drop them and apply the change as one step: with one of them still
     * live it refuses the change, and it refuses the removal by itself from anyone outside the payment.
     */
    private suspend fun expensePayload(e: ExpenseEntity): JsonObject {
        val row = payloadJson.encodeToJsonElement(ExpenseEntity.serializer(), e).jsonObject
        val removed = unsentPaymentRemovals(e.id)
        if (removed.isEmpty()) return row
        return JsonObject(row + ("void_payment_ids" to JsonArray(removed.map { JsonPrimitive(it.id) })))
    }

    private suspend fun unsentPaymentRemovals(expenseId: String): List<SettlementEntity> {
        val ids = db.historyEventDao().payerChangeRemovals(expenseId).mapNotNullTo(HashSet()) { it.payerChangePaymentId() }
        if (ids.isEmpty()) return emptyList()
        return table<SettlementEntity>("settlements").dirty(db.rowSyncStateDao()).filter { it.id in ids && it.deletedAt != null }
    }

    /**
     * Puts back the payments [result] says still count, so a payer change that lost does not leave them removed
     * here only. A server that predates `kept_payments` never removed any.
     */
    private suspend fun restoreKeptPayments(expenseId: String, result: MergeResult) {
        val removed = unsentPaymentRemovals(expenseId).associateBy { it.id }
        if (removed.isEmpty()) return
        val kept = result.keptPayments?.filter { it.id in removed }
            ?: if (result.status == "superseded") removed.values.map { it.copy(deletedAt = null) } else return
        if (kept.isEmpty()) return
        db.settlementDao().upsertAll(kept)
        table<SettlementEntity>("settlements").markSynced(db.rowSyncStateDao(), kept)
        val keptIds = kept.mapTo(HashSet()) { it.id }
        db.historyEventDao().upsertAll(
            db.historyEventDao().payerChangeRemovals(expenseId).filter { it.payerChangePaymentId() in keptIds }.map { it.asKeptPayment() },
        )
    }

    /** The causal base [e]'s split edit is sent against. */
    private suspend fun baseSplitFor(
        e: ExpenseEntity,
        st: ExpenseSyncStateEntity?,
    ): Long {
        // The causal base is our last server-confirmed split version. With a sync-state row that's just
        // its syncedSplitVersion. WITHOUT one (st == null) it's usually a clean create, so the local
        // split_version is the base. But st == null WITH a local split edit already applied
        // (split_version > 1) can also be a lost create-response: the server DID insert on an earlier
        // push whose confirmation never landed, then a later split edit advanced our split_version.
        // Using the local split_version as base would then compute client_changed=false and silently
        // DROP that split edit (#7). Pre-flight the server row: if it exists, seed sync state from it and
        // use ITS split_version as the base; only a genuinely absent row is a clean create.
        return when {
            st != null -> {
                st.syncedSplitVersion
            }

            e.splitVersion > 1 -> {
                val serverRow =
                    client
                        .from("expenses")
                        .select(Columns.ALL) { filter { eq("id", e.id) } }
                        .decodeList<ExpenseEntity>()
                        .firstOrNull()
                if (serverRow != null) {
                    db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity(e.id, serverRow.rowVersion, serverRow.splitVersion))
                    serverRow.splitVersion
                } else {
                    e.splitVersion // genuinely absent → clean create with a pre-push split edit
                }
            }

            else -> {
                e.splitVersion
            }
        }
    }

    /** Adopt `merge_expense`'s canonical answer for [e], unless [e] changed while the call was in flight. */
    private suspend fun adoptMerge(
        e: ExpenseEntity,
        sentRowVersion: Long,
        baseSplit: Long,
        result: MergeResult,
    ) {
        val canonical = result.expense
        if (canonical != null) {
            // Adopt the canonical ONLY if the local expense didn't change while the RPC was in flight
            // (#8): a user edit during the round-trip bumped row_version, and blindly adopting would
            // silently clobber it (and never re-dirty). When skipped, we leave the expense dirty (no
            // sync-state stamp, no notice) so the next push carries that newer edit.
            val adopted =
                if (canonical.splitMode == SPLIT_MODE_ITEMIZED) {
                    // A bill's shares are a LOCAL derived materialization, not server truth. A Zone-1-only
                    // (title fix) or superseded merge returns the server's frozen/stale shares, so adopt
                    // ONLY the canonical expense row and re-derive shares from the local items/claims —
                    // never the server share set, which would tombstone the correct derived rows (P0 #3).
                    db
                        .expenseDao()
                        .upsertFromServerIfUnchanged(sentRowVersion, canonical)
                        .also { if (it) billMaterializer.materialize(canonical, now = canonical.updatedAt) }
                } else {
                    db.expenseDao().overwriteFromServerIfUnchanged(sentRowVersion, canonical, result.shares, now = canonical.updatedAt)
                }
            if (adopted) {
                restoreKeptPayments(e.id, result)
                db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity(e.id, canonical.rowVersion, canonical.splitVersion))
                if (result.status == "superseded") {
                    db.supersededNoticeDao().upsert(
                        SupersededNoticeEntity(e.id, e.groupId, createdAt = canonical.updatedAt),
                    )
                }
            }
        } else {
            // Defensive: the RPC returned no canonical row. Mark synced at the base we sent so this
            // expense doesn't hot-loop; the next real change re-dirties it.
            db.expenseSyncStateDao().upsert(ExpenseSyncStateEntity(e.id, e.rowVersion, baseSplit))
        }
    }

    /**
     * Sends one bill (its group's roster, the expense and its item rows) in a single `save_bill` call and,
     * with [mintLink], gets the bill's link back in the same answer.
     *
     * The share screen opens the moment a one-time split is saved, while [push] is still debounced and
     * sends each table as its own request, so the link RPCs kept answering "expense not found". Only rows
     * this device hasn't sent go up, and they are stamped synced exactly as [push] stamps them, so the
     * next push finds them clean. Returns null when sync is closed for [actorUserId]. Throws when the
     * server refuses anything; the call is one transaction, so nothing was written then.
     */
    suspend fun saveBill(
        expenseId: String,
        actorUserId: String,
        mintLink: Boolean,
        now: Long,
    ): SavedBillLink? =
        gate.withSync(actorUserId) { saveBillLocked(expenseId, actorUserId, mintLink, now) }

    private suspend fun saveBillLocked(
        expenseId: String,
        actorUserId: String,
        mintLink: Boolean,
        now: Long,
    ): SavedBillLink {
        val e = db.expenseDao().getById(expenseId) ?: error("save_bill: no local expense $expenseId")
        val gid = e.groupId
        val states = db.rowSyncStateDao()
        val membersTable = table<MemberEntity>("members")
        val usersTable = table<UserEntity>("users")
        val groupsTable = table<GroupEntity>("groups")
        val itemsTable = table<ExpenseItemEntity>("expense_items")
        val claimsTable = table<ItemClaimEntity>("item_claims")
        val itemSharesTable = table<ItemShareEntity>("item_shares")
        val participantsTable = table<BillParticipantEntity>("bill_participants")

        val rosterIds = db.memberDao().allForSync().filter { it.groupId == gid }.mapTo(HashSet()) { it.userId }
        val roster = membersTable.dirty(states).filter { it.groupId == gid }
        val departing = roster.any { it.userId == actorUserId && it.status == MemberEntity.STATUS_LEFT }
        val members = roster.filterNot { departing && (it.userId == actorUserId || it.isAdmin) }
        val users = usersTable.dirty(states).filter { it.id in rosterIds }
        val groups = groupsTable.dirty(states).filter { !departing && it.id == gid }
        val items = itemsTable.dirty(states).filter { it.expenseId == expenseId }
        val claims = claimsTable.dirty(states).filter { it.expenseId == expenseId }
        val itemShares = itemSharesTable.dirty(states).filter { it.expenseId == expenseId }
        val participants = participantsTable.dirty(states).filter { it.expenseId == expenseId }

        val st = db.expenseSyncStateDao().all().firstOrNull { it.expenseId == expenseId }
        val sendExpense = st?.syncedVersion != e.rowVersion
        val baseSplit = if (sendExpense) baseSplitFor(e, st) else 0L
        val shares = if (!sendExpense || e.deletedAt != null) emptyList() else db.shareDao().getByExpense(e.id)

        val result =
            client.postgrest
                .rpc(
                    "save_bill",
                    SaveBillParams(
                        actor = actorUserId,
                        expenseId = expenseId,
                        now = now,
                        mintLink = mintLink,
                        users = users,
                        groups = groups,
                        members = members,
                        expense = if (sendExpense) expensePayload(e) else null,
                        shares = shares,
                        baseSplitVersion = baseSplit,
                        items = items,
                        claims = claims,
                        itemShares = itemShares,
                        participants = participants,
                    ),
                ).decodeAs<SaveBillResult>()

        db.useWriterConnection { writer ->
            writer.immediateTransaction {
                membersTable.markSynced(states, members)
                usersTable.markSynced(states, users)
                groupsTable.markSynced(states, groups)
                val merge = result.expense
                if (merge?.status == "superseded") {
                    // The caller's menu lost. Discard only that exact attempted edit. A newer
                    // local edit made in flight must stay dirty, including all of its children.
                    val winner = checkNotNull(result.canonical) { "Awaiting server support for bill conflicts" }
                    if (db.expenseDao().getById(expenseId) != e ||
                        itemsTable.dirty(states).filter { it.expenseId == expenseId } != items ||
                        claimsTable.dirty(states).filter { it.expenseId == expenseId } != claims ||
                        itemSharesTable.dirty(states).filter { it.expenseId == expenseId } != itemShares ||
                        participantsTable.dirty(states).filter { it.expenseId == expenseId } != participants
                    ) return@immediateTransaction
                    val stamp = checkNotNull(merge.expense).updatedAt
                    restoreBillRows(
                        itemsTable, winner.items, { it.id },
                        { db.expenseItemDao().allForSync().filter { it.expenseId == expenseId } },
                        { db.expenseItemDao().softDeleteByIds(it, stamp) },
                        { db.expenseItemDao().upsertAll(it) },
                    )
                    restoreBillRows(
                        claimsTable, winner.claims, { it.id },
                        { db.itemClaimDao().allForSync().filter { it.expenseId == expenseId } },
                        { db.itemClaimDao().softDeleteByIds(it, stamp) },
                        { db.itemClaimDao().upsertAll(it) },
                    )
                    restoreBillRows(
                        itemSharesTable, winner.portions, { it.id },
                        { db.itemShareDao().allForSync().filter { it.expenseId == expenseId } },
                        { db.itemShareDao().softDeleteByIds(it, stamp) },
                        { db.itemShareDao().upsertAll(it) },
                    )
                    restoreBillRows(
                        participantsTable, winner.participants, { it.id },
                        { db.billParticipantDao().allForSync().filter { it.expenseId == expenseId } },
                        { db.billParticipantDao().softDeleteByIds(it, stamp) },
                        { db.billParticipantDao().upsertAll(it) },
                    )
                } else {
                    itemsTable.markSynced(states, items)
                    claimsTable.markSynced(states, claims)
                    itemSharesTable.markSynced(states, itemShares)
                    participantsTable.markSynced(states, participants)
                }
                if (sendExpense) adoptMerge(e, e.rowVersion, baseSplit, checkNotNull(merge))
            }
        }
        return result.link ?: SavedBillLink()
    }

    private suspend fun <T : Any> restoreBillRows(
        table: SyncTable<T>,
        canonical: List<T>,
        key: (T) -> String,
        local: suspend () -> List<T>,
        retire: suspend (List<String>) -> Unit,
        replace: suspend (List<T>) -> Unit,
    ) {
        val ids = canonical.mapTo(hashSetOf(), key)
        val missing = local().map(key).filterNot { it in ids }
        if (missing.isNotEmpty()) retire(missing)
        if (canonical.isNotEmpty()) replace(canonical)
        table.markSynced(db.rowSyncStateDao(), local())
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> table(name: String): SyncTable<T> = upsertTables.first { it.name == name } as SyncTable<T>

    /**
     * A full round trip: push local mutations, then pull the latest.
     *
     * The pull runs even when the push failed. A row the server will never accept (RLS refusing a row
     * this account does not own) used to fail every push, and skipping the pull on top of that meant
     * the account's real groups never loaded at all. Pulling over unpushed local edits is safe and
     * already happens on every push-notification pull: [keepNewer] keeps the newer local copy and
     * expenses keep their dirty guard. The pull's error wins the return because it is the one that
     * decides whether anything loaded; otherwise the push's error is still reported.
     */
    suspend fun syncNow(userId: String): AppResult<Unit> {
        val pushed = push(userId)
        val pulled = pull(userId)
        return if (pulled is AppResult.Err) pulled else pushed
    }

    /** Every server row one [pull] lands, downloaded before anything touches Room. */
    @Suppress("LongParameterList") // One field per pulled table: a plain carrier, not an API.
    private class LedgerSnapshot(
        val groups: List<GroupEntity>,
        val members: List<MemberEntity>,
        val expenses: List<ExpenseEntity>,
        val shares: List<ShareEntity>,
        val settlements: List<SettlementEntity>,
        val allocations: List<SettlementAllocationEntity>,
        val categories: List<CategoryEntity>,
        val conflicts: List<ConflictEntity>,
        val claimAnswers: List<PlaceholderClaimAnswerEntity>,
        val personLinks: List<PersonLinkEntity>,
        val dismissals: List<GroupSuggestionDismissalEntity>,
        val userBlocks: List<UserBlockEntity>,
        val editConflicts: List<ExpenseEditConflictEntity>,
        val comments: List<CommentEntity>,
        val blockedUsers: List<ExpenseBlockedUserEntity>,
        val receipts: List<ReceiptEntity>,
        val paymentProofs: List<PaymentProofEntity>,
        val history: List<HistoryEventEntity>,
        val expenseItems: List<ExpenseItemEntity>,
        val itemClaims: List<ItemClaimEntity>,
        val itemShares: List<ItemShareEntity>,
        val billParticipants: List<BillParticipantEntity>,
        val pendingItemEdits: List<PendingItemEditEntity>,
        val users: List<UserEntity>,
    )

    /**
     * Download [pull]'s rows for [groupIds] in parallel, following the only real dependencies: the
     * expense-keyed tables need the expense ids, and `users` needs the ids named by members, payers and
     * shares. Everything else starts at once, at most [PULL_PARALLELISM] requests in flight. One query
     * after another made a pull cost ~40 sequential round trips (2.3s from a datacenter, far more on a
     * phone); this overlaps them.
     *
     * All-or-nothing, like the sequential version: the first failure cancels the rest and is rethrown
     * to [pull]'s `runCatchingSync`, and nothing has been written to Room yet. A job waits on another
     * job's result only OUTSIDE its permit, so a dependency can never deadlock behind the cap.
     */
    @Suppress("LongMethod") // One line per pulled table; splitting it would scatter the dependency graph.
    private suspend fun fetchLedger(
        userId: String,
        groupIds: List<String>,
    ): LedgerSnapshot =
        coroutineScope {
            val permits = Semaphore(PULL_PARALLELISM)

            // Expenses first: the ten expense-keyed queries are waiting on its ids.
            val expenses = async { permits.withPermit { selectIn<ExpenseEntity>("expenses", "group_id", groupIds) } }
            val expenseIds = async { expenses.await().map { it.id } }

            fun <T> byExpense(fetch: suspend (List<String>) -> List<T>): Deferred<List<T>> =
                async {
                    val ids = expenseIds.await()
                    if (ids.isEmpty()) emptyList() else permits.withPermit { fetch(ids) }
                }

            val groups = async { permits.withPermit { selectIn<GroupEntity>("groups", "id", groupIds) } }
            val members = async { permits.withPermit { selectIn<MemberEntity>("members", "group_id", groupIds) } }
            val shares = byExpense { selectIn<ShareEntity>("shares", "expense_id", it) }
            // Allocations are synced ground truth — the client derives each share's remaining from them.
            val settlements = async { permits.withPermit { selectIn<SettlementEntity>("settlements", "group_id", groupIds) } }
            val allocations =
                async { permits.withPermit { selectIn<SettlementAllocationEntity>("settlement_allocations", "group_id", groupIds) } }
            val categories = async { permits.withPermit { selectIn<CategoryEntity>("categories", "group_id", groupIds) } }
            val conflicts = async { permits.withPermit { selectIn<ConflictEntity>("conflicts", "group_id", groupIds) } }
            // "That name is not me" answers. Group-scoped rather than user-scoped on purpose: knowing that
            // EVERY member ruled a name out is what makes it confirmed account-less.
            val claimAnswers =
                async { permits.withPermit { selectIn<PlaceholderClaimAnswerEntity>("placeholder_claim_answers", "group_id", groupIds) } }
            // People tab links and the make-a-group card's dismissals are the owner's own, never group-scoped.
            val personLinks = async { permits.withPermit { selectIn<PersonLinkEntity>("person_links", "owner_user_id", listOf(userId)) } }
            val dismissals =
                async {
                    permits.withPermit {
                        selectIn<GroupSuggestionDismissalEntity>("group_suggestion_dismissals", "owner_user_id", listOf(userId))
                    }
                }
            val userBlocks = async { permits.withPermit { selectIn<UserBlockEntity>("user_blocks", "owner_user_id", listOf(userId)) } }
            val editConflicts =
                async { permits.withPermit { selectIn<ExpenseEditConflictEntity>("expense_edit_conflicts", "group_id", groupIds) } }
            val paymentProofs = async { permits.withPermit { selectIn<PaymentProofEntity>("payment_proofs", "group_id", groupIds) } }
            // Expense activity (F5), chat blocks (CHAT_MODERATION_SPEC.md), receipts and history hang off the expense.
            val comments = byExpense { selectIn<CommentEntity>("comments", "expense_id", it) }
            val blockedUsers = byExpense { selectIn<ExpenseBlockedUserEntity>("expense_blocked_users", "expense_id", it) }
            val receipts = byExpense { selectIn<ReceiptEntity>("receipts", "expense_id", it) }
            val history = byExpense { selectIn<HistoryEventEntity>("expense_history", "expense_id", it) }
            // "Split the bill" items, claims, portions and roster hang off the expense, keyed by expense_id like shares.
            val expenseItems = byExpense { selectIn<ExpenseItemEntity>("expense_items", "expense_id", it) }
            val itemClaims = byExpense { selectIn<ItemClaimEntity>("item_claims", "expense_id", it) }
            val itemShares = byExpense { selectIn<ItemShareEntity>("item_shares", "expense_id", it) }
            val billParticipants = byExpense { selectIn<BillParticipantEntity>("bill_participants", "expense_id", it) }
            // Web guests' menu edits (WEB_CLAIM_SPEC.md §2.7). Pull-heavy: guests write them from the browser.
            val pendingItemEdits = byExpense { selectIn<PendingItemEditEntity>("pending_item_edits", "expense_id", it) }
            val users =
                async {
                    val ids =
                        (
                            members.await().map { it.userId } +
                                expenses.await().mapNotNull { it.payerUserId } +
                                shares.await().map { it.userId }
                        ).distinct()
                    if (ids.isEmpty()) emptyList() else permits.withPermit { selectIn<UserEntity>("users", "id", ids) }
                }

            LedgerSnapshot(
                groups = groups.await(),
                members = members.await(),
                expenses = expenses.await(),
                shares = shares.await(),
                settlements = settlements.await(),
                allocations = allocations.await(),
                categories = categories.await(),
                conflicts = conflicts.await(),
                claimAnswers = claimAnswers.await(),
                personLinks = personLinks.await(),
                dismissals = dismissals.await(),
                userBlocks = userBlocks.await(),
                editConflicts = editConflicts.await(),
                comments = comments.await(),
                blockedUsers = blockedUsers.await(),
                receipts = receipts.await(),
                paymentProofs = paymentProofs.await(),
                history = history.await(),
                expenseItems = expenseItems.await(),
                itemClaims = itemClaims.await(),
                itemShares = itemShares.await(),
                billParticipants = billParticipants.await(),
                pendingItemEdits = pendingItemEdits.await(),
                users = users.await(),
            )
        }

    /**
     * `column in (values)`, chunked. One unchunked `id=in.(…)` carries every id in the URL, so past the
     * gateway's URL limit EVERY pull fails permanently — and it lands first on the most engaged group.
     * Chunking here fixes all call sites at once. Do not "simplify" this to an unfiltered full-table
     * select: that breaks the moment RLS is tightened.
     */
    private suspend inline fun <reified T : Any> selectIn(
        table: String,
        column: String,
        values: List<String>,
    ): List<T> =
        chunkedSelect(values) { chunk ->
            // Request size and response cap are independent: a short page may be a server cap, so the
            // end is decided by the exact total PostgREST reports in Content-Range, not by page size.
            pagedSelect { offset ->
                val response = client.from(table).select(Columns.ALL) {
                    filter { isIn(column, chunk) }
                    order("id", Order.ASCENDING)
                    range(offset, offset + PAGE_SIZE - 1)
                    count(Count.EXACT)
                }
                if (table == "members" && column == "user_id" && offset == 0L) observeServerClock(response.headers)
                Page(response.decodeList<T>(), response.countOrNull())
            }
        }

    private suspend inline fun <reified T : Any> upsertAll(
        table: String,
        rows: List<T>,
    ) {
        if (rows.isNotEmpty()) client.from(table).upsert(rows)
    }

    private inline fun runCatchingSync(block: () -> Unit): AppResult<Unit> =
        try {
            block()
            AppResult.Ok(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Err(classifySyncError(e))
        }

    companion object {
        /** Reserved `row_sync_state` table name whose one row names the account this cache belongs to. */
        private const val CACHE_OWNER = "__cache_owner"

        /** Max ids per `in.(…)` filter — see [selectIn]. */
        const val SELECT_IN_CHUNK: Int = 100

        /** Rows asked for per request — see [pagedSelect]. */
        const val PAGE_SIZE: Long = 500

        /**
         * Most pull requests in flight at once — see [fetchLedger]. Matches OkHttp's default per-host
         * limit (5), so Android and iOS (Darwin) pull with the same parallelism.
         */
        const val PULL_PARALLELISM: Int = 5

        /** One page of a select, plus the exact total the server reported for the whole query (if any). */
        internal class Page<T>(
            val rows: List<T>,
            val total: Long?,
        )

        /**
         * The page loop behind [selectIn]: keep asking from the next offset until the rows collected
         * reach the server's exact [Page.total]. A page shorter than [PAGE_SIZE] does NOT end it on its
         * own, because PostgREST's `max_rows` can cap a page below what was asked. Without a total it
         * falls back to stopping on an empty page, the old behaviour, which costs one extra request.
         * Not inline and not a member for the same 64KB reason as [chunkedSelect]; `internal` so
         * [SyncEngineTest] can pin it without a live client.
         */
        internal suspend fun <T> pagedSelect(fetchPage: suspend (offset: Long) -> Page<T>): List<T> {
            val out = ArrayList<T>()
            while (true) {
                val page = fetchPage(out.size.toLong())
                out += page.rows
                if (page.rows.isEmpty()) return out
                val total = page.total ?: continue
                if (out.size >= total) return out
            }
        }

        /**
         * The chunk loop behind [selectIn], deliberately NOT inline and NOT a member. [pull] inlines
         * [selectIn] at ~25 call sites and is already close to the JVM's 64KB per-method ceiling (see
         * [land]); keeping the loop — and the request's whole suspension state machine, which rides in
         * the [fetch] lambda's own class — out of the inlined body is what stops chunking from blowing
         * that limit. `internal` so [SyncEngineTest] can pin it without a live client.
         */
        internal suspend fun <T> chunkedSelect(
            values: List<String>,
            fetch: suspend (List<String>) -> List<T>,
        ): List<T> {
            if (values.isEmpty()) return emptyList()
            if (values.size <= SELECT_IN_CHUNK) return fetch(values)
            val out = ArrayList<T>(values.size)
            for (chunk in values.chunked(SELECT_IN_CHUNK)) out += fetch(chunk)
            return out
        }

        /**
         * Turn a sync exception into the error it actually is. Everything used to collapse into
         * `Network.Unreachable`, so an RLS denial, a serialization drift and a dead radio were
         * indistinguishable — which is what made every other sync defect invisible in production.
         *
         * `internal` so [SyncEngineTest] can pin the mapping without a live client.
         */
        internal fun classifySyncError(e: Throwable): AppError =
            when (e) {
                is RestException -> {
                    when (e.statusCode) {
                        401 -> AppError.SessionExpired
                        403 -> AppError.NotAuthorized
                        else -> AppError.Backend(e.statusCode, e.error, e.description ?: e.message)
                    }
                }

                is HttpRequestTimeoutException -> {
                    AppError.Network(AppError.Network.Kind.Timeout, e)
                }

                is HttpRequestException -> {
                    AppError.Network(AppError.Network.Kind.Unreachable, e)
                }

                is SupabaseEncodingException -> {
                    AppError.Backend(null, "decode", e.message)
                }

                is SerializationException -> {
                    AppError.Backend(null, "decode", e.message)
                }

                is IOException -> {
                    AppError.Network(AppError.Network.Kind.Unreachable, e)
                }

                else -> {
                    AppError.Unexpected(e)
                }
            }

        /**
         * Keep only the incoming rows that are at least as new as the local copy (by `updated_at`). A row
         * the local DB has *newer* is dropped so the pull can't clobber an unsynced local edit (Rule 5) —
         * a just-recorded settle, a claimed/soft-left placeholder member, or a Settings rename that hasn't
         * pushed yet. Rows absent locally pass through (new from the server). `internal` so [SyncEngineTest]
         * can exercise the guard without standing up a Supabase client.
         *
         * **[horizon] is the newest timestamp worth believing** ([ServerClock.trustHorizonMillis]), and it
         * is what stops one wrong clock from pinning a field forever. A device set a year forward stamps a
         * row in 2027 and pushes it; every device that pulls that row then drops every honest later edit,
         * because the poisoned stamp is "newer" than all of them, and no correctly-clocked device can ever
         * out-stamp it. Two rules follow from treating a stamp past the horizon as a wrong clock rather
         * than as a later edit:
         *
         * - a **local** stamp past the horizon is no evidence of newness, so the row accepts the next
         *   honest edit instead of being pinned (this is the half that heals an already-poisoned row);
         * - an **incoming** stamp past the horizon is compared as if it were the horizon, so it cannot
         *   beat a genuinely newer local edit on its way in.
         *
         * The tradeoff, stated: on a device whose *own* clock is the wrong one, a local row it stamped
         * past the horizon yields to the server's copy. That device is already writing fiction, and the
         * write clamp in [ServerClock] is what stops it producing such stamps in the first place.
         */
        internal inline fun <T> keepNewer(
            incoming: List<T>,
            local: List<T>,
            id: (T) -> String,
            updatedAt: (T) -> Long,
            horizon: Long = Long.MAX_VALUE,
        ): List<T> {
            if (incoming.isEmpty()) return incoming
            val localTs = local.associate { id(it) to updatedAt(it) }
            return incoming.filter {
                val mine = localTs[id(it)] ?: Long.MIN_VALUE
                mine > horizon || mine <= minOf(updatedAt(it), horizon)
            }
        }

        /**
         * The groups a pull should hydrate: the ones this user is still ACTIVE in.
         *
         * A soft-leave keeps the `members` row deliberately — historical shares have to keep resolving to
         * a name — so the full membership set is the wrong question to ask here. `internal` and pure so
         * [SyncEngineTest] can pin it without a Supabase client.
         */
        internal fun activeGroupIds(memberships: List<MemberEntity>): List<String> =
            memberships
                .filter { it.status == MemberEntity.STATUS_ACTIVE }
                .map { it.groupId }
                .distinct()

        /** The expense table, which pushes through `merge_expense` rather than as a dirty-row upsert. */
        internal const val EXPENSES_TABLE: String = "expenses"

        /** Pushed before [EXPENSES_TABLE] — see the ordering note in [push]. */
        internal val ROSTER_TABLES: Set<String> = setOf("users", "groups", "members")

        /**
         * Every table [push] sends. **The** list, and the reason it is here rather than in three places:
         * it used to be maintained by hand in `SyncManager.SYNC_TABLES`, in `push`, and in
         * [countPendingLocalWrites], and the first had already drifted — it was missing
         * `expense_blocked_users` and `pending_item_edits`, so a local write to either never triggered
         * the debounced push and sat until the 60s fallback tick, and it listed `shares`, which `push`
         * never sends, so every share materialization fired a full push cycle carrying nothing.
         *
         * Consumers: `SyncManager` watches these tables for local writes, `push` and
         * [countPendingLocalWrites] walk the [upsertTables] objects that carry these names (pinned to
         * this list by [SyncEngine]'s `init` check), and `SignOutWipeDao.WIPED_TABLES` is pinned against
         * it by `SyncedTablesTest` — a synced table the sign-out wipe misses is #24's leak coming back.
         */
        internal val SYNCED_TABLES: List<String> =
            listOf(
                "users",
                "groups",
                "members",
                EXPENSES_TABLE,
                "settlements",
                "settlement_allocations",
                "conflicts",
                "expense_edit_conflicts",
                "comments",
                "expense_blocked_users",
                "receipts",
                "payment_proofs",
                "categories",
                "expense_history",
                "expense_items",
                "item_claims",
                "item_shares",
                "bill_participants",
                "pending_item_edits",
                "placeholder_claim_answers",
                "person_links",
                "group_suggestion_dismissals",
                "user_blocks",
            )
    }
}
