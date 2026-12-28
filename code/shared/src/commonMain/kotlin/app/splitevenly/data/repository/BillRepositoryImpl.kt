package app.splitevenly.data.repository

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.asErr
import app.splitevenly.core.error.asOk
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.ExpenseStatus
import app.splitevenly.data.db.dao.BillParticipantDao
import app.splitevenly.data.db.dao.BillWriteDao
import app.splitevenly.data.db.dao.ExpenseDao
import app.splitevenly.data.db.dao.ExpenseItemDao
import app.splitevenly.data.db.dao.HistoryEventDao
import app.splitevenly.data.db.dao.ItemClaimDao
import app.splitevenly.data.db.dao.ItemShareDao
import app.splitevenly.data.db.dao.PendingItemEditDao
import app.splitevenly.data.db.dao.SettlementDao
import app.splitevenly.data.db.dao.ShareDao
import app.splitevenly.data.db.dao.UserBlockDao
import app.splitevenly.data.db.entity.BillParticipantEntity
import app.splitevenly.data.db.entity.ExpenseEntity
import app.splitevenly.data.db.entity.ExpenseItemEntity
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.ItemClaimEntity
import app.splitevenly.data.db.entity.ItemShareEntity
import app.splitevenly.data.remote.supabase.JoinItemPortionGateway
import app.splitevenly.data.remote.supabase.JoinItemPortionOutcome
import app.splitevenly.domain.activity.HistoryEventType
import app.splitevenly.domain.expense.BillClaimView
import app.splitevenly.domain.expense.BillExtrasInput
import app.splitevenly.domain.expense.BillItem
import app.splitevenly.domain.expense.BillItemView
import app.splitevenly.domain.expense.BillParticipantView
import app.splitevenly.domain.expense.BillShareView
import app.splitevenly.domain.expense.BillView
import app.splitevenly.domain.expense.EditBill
import app.splitevenly.domain.expense.IndividualClaim
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.expense.NewBill
import app.splitevenly.domain.expense.PendingBillEdit
import app.splitevenly.domain.expense.SPLIT_MODE_ITEMIZED
import app.splitevenly.domain.expense.ServingSnapshot
import app.splitevenly.domain.expense.SharedMember
import app.splitevenly.domain.expense.SharedPortion
import app.splitevenly.domain.expense.UnresolvedBill
import app.splitevenly.domain.expense.billTotalProblem
import app.splitevenly.domain.expense.billTotalSubunits
import app.splitevenly.domain.expense.perUnitSubunits
import app.splitevenly.domain.expense.splitBill
import app.splitevenly.domain.repository.BillRepository
import app.splitevenly.newId
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.EvAnalytics
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Local-first [BillRepository] (the "Split the bill" itemized flow).
 *
 * The design centre of gravity is that an itemized expense's `shares` are a **derived materialization**
 * of its items + claims + extras — not user input. [materializeShares] runs [splitBill] and writes the
 * result with **deterministic share ids** (`"<expenseId>__<userId>"`), so (a) every device computes the
 * same rows from the same synced claims and converges without a CAS, and (b) re-deriving on an edit
 * updates the *same* row id, keeping settlement allocations linked (editing a price never wipes a
 * payment). Claims are partitioned by user, so the live multi-device claim layer is conflict-free.
 *
 * Unlike a normal expense, a bill does **not** enforce `Σ shares == amount` while claiming: the amount
 * is the full bill total (items + extras), but shares only cover what's been claimed so far. The Finish
 * flow assigns any leftover before the bill is treated as settled.
 */
@OptIn(ExperimentalTime::class)
class BillRepositoryImpl(
    private val expenseDao: ExpenseDao,
    private val expenseItemDao: ExpenseItemDao,
    private val itemClaimDao: ItemClaimDao,
    private val itemShareDao: ItemShareDao,
    private val billParticipantDao: BillParticipantDao,
    private val shareDao: ShareDao,
    // NOT an optional ctor dep: the two writes it owns are the ones whose halves cost money when they
    // come apart (R4, R8), so there is no "legacy behaviour" fallback worth having. Same reasoning as
    // `GroupRepositoryImpl`'s `placeholderMergeDao`.
    private val billWriteDao: BillWriteDao,
    private val clock: Clock = Clock.System,
    // Optional activity log (F5). Null in unit tests => no history rows; production DI wires it.
    private val historyEventDao: HistoryEventDao? = null,
    // Analytics: null in unit tests; production DI passes AndroidAnalytics.
    private val analytics: EvAnalytics? = null,
    // The atomic server-side join RPC (spec §5.3). Null in unit tests / offline-stub builds => joining
    // someone else's already-claimed line is unavailable rather than risking a local cross-user write.
    private val joinItemGateway: JoinItemPortionGateway? = null,
    // Null in unit tests that record no payments; a payer change on a bill with payments is then refused.
    private val settlementDao: SettlementDao? = null,
    // Web guests' menu changes (spec §2.7). Null in unit tests that predate the web claim work => the
    // history surface is simply empty, which is the correct reading of "no web guest has changed
    // anything" rather than a failure.
    private val pendingItemEditDao: PendingItemEditDao? = null,
    // Hides the names of bills added by people this account blocked. Null in unit tests.
    private val blockDao: UserBlockDao? = null,
) : BillRepository {
    private val blockedIds: Flow<List<String>> = blockDao?.observeBlockedIds()?.distinctUntilChanged() ?: flowOf(emptyList())

    // The bill's shares are a derived materialization of its items + claims + extras. The same derivation
    // runs from SyncEngine on pull (P0 #3), so it lives in a shared collaborator, not inline here.
    private val materializer = BillMaterializer(expenseDao, expenseItemDao, itemClaimDao, itemShareDao, shareDao, billParticipantDao)

    // The payer's half of the web claim flow. Null DAO => no web guest has changed anything, which is
    // the correct reading of an empty history rather than a failure.
    private val pendingEdits =
        pendingItemEditDao?.let {
            BillPendingEdits(expenseDao, expenseItemDao, itemClaimDao, itemShareDao, it, materializer, clock)
        }
    private val remainder = BillRemainder(expenseDao, expenseItemDao, itemClaimDao, itemShareDao, materializer, clock)

    // Deterministic ids for USER-PARTITIONED rows (#5). Two devices assigning the same person to the same
    // slot used to mint two random PKs; the loser's upsert then violated the active unique index (23505)
    // and aborted the ENTIRE push (every table after it too), wedging sync permanently. Keying the id on
    // the slot means concurrent writers converge on one PK and upsert instead of colliding. A re-add also
    // lands back on its own tombstone (resurrects it) instead of leaving a duplicate. Mirrors the `shares`
    // "<expenseId>__<userId>" convention. NOTE: existing random-id rows are found by (item,user[,portion])
    // and updated in place, so only the CREATE path adopts these ids — old rows keep working.
    private fun claimId(
        itemId: String,
        userId: String,
    ) = "${itemId}__$userId"

    private fun participantId(
        expenseId: String,
        userId: String,
    ) = "${expenseId}__$userId"

    private fun shareId(
        itemId: String,
        userId: String,
        portionId: String?,
    ) = "${itemId}__${userId}__${portionId ?: "leftover"}"

    override fun observeBill(expenseId: ExpenseId): Flow<BillView?> =
        combine(
            expenseDao.observeById(expenseId.value),
            expenseItemDao.observeByExpense(expenseId.value),
            itemClaimDao.observeByExpense(expenseId.value),
            itemShareDao.observeByExpense(expenseId.value),
            billParticipantDao.observeByExpense(expenseId.value),
        ) { expense, items, claims, shares, participants ->
            expense ?: return@combine null
            val itemViews = items.map { it.toView() }
            val claimViews = claims.map { it.toView() }
            val shareViews = shares.map { it.toView() }
            val extras = expense.toExtras()
            val result =
                splitBill(
                    itemViews.toBillItems(),
                    claimViews.toIndividualClaims(),
                    shareViews.toSharedMembers(),
                    extras.toEngine(),
                    participants = participants.map { UserId(it.userId) },
                    sharedPortions = shareViews.toSharedPortions(),
                )
            BillView(
                expense = expense.toDomain(),
                items = itemViews,
                claims = claimViews,
                shares = shareViews,
                participants = participants.map { BillParticipantView(UserId(it.userId), it.doneAt) },
                extras = extras,
                tabByUser = result.owedByUser,
                tabBreakdownByUser = result.breakdownByUser,
                reconcile = result.items,
                perItemByUser = result.perItemByUser,
            ) to expense
        }.combine(blockedIds) { shown, blocked -> shown?.let { (view, row) -> view.copy(expense = row.toShown(blocked)) } }

    override suspend fun createBill(input: NewBill): AppResult<ExpenseId> {
        validate(input.title, input.items.map { it.quantity to it.lineTotalSubunits }, input.extras)?.let { return it }

        val now = clock.nowEpochMillis()
        val expenseId = newId()
        val amount = total(input.items.map { it.quantity to it.lineTotalSubunits }, input.extras)
        val expense =
            ExpenseEntity(
                id = expenseId,
                groupId = input.groupId.value,
                title = input.title.trim(),
                amountSubunits = amount,
                currency = input.currency,
                expenseDate = input.expenseDate,
                payerUserId = input.payerUserId?.value,
                splitMode = SPLIT_MODE_ITEMIZED,
                taxSubunits = input.extras.taxSubunits,
                otherChargesSubunits = input.extras.otherChargesSubunits,
                tipSubunits = input.extras.tipSubunits,
                tipSplitMode = input.extras.tipSplitMode.name,
                gratuitySubunits = input.extras.gratuitySubunits,
                discountSubunits = input.extras.discountSubunits,
                categoryId = input.categoryId,
                status = ExpenseStatus.ACTIVE,
                createdBy = input.createdBy.value,
                createdAt = now,
                updatedAt = now,
                // Track F: a fresh bill stamps every Zone-1 field at `now` and starts the split at gen 1.
                titleUpdatedAt = now,
                notesUpdatedAt = now,
                categoryUpdatedAt = now,
                dateUpdatedAt = now,
                splitVersion = 1,
                splitUpdatedBy = input.createdBy.value,
            )
        val items =
            input.items.mapIndexed { index, item ->
                ExpenseItemEntity(
                    id = newId(),
                    expenseId = expenseId,
                    groupId = input.groupId.value,
                    label = item.label.trim(),
                    quantity = item.quantity,
                    unitPriceSubunits = perUnitSubunits(item.lineTotalSubunits, item.quantity),
                    lineTotalSubunits = item.lineTotalSubunits,
                    sortOrder = index,
                    createdAt = now,
                    updatedAt = now,
                )
            }
        // Participants: whoever the creator picked, plus the creator and payer (they're always on the bill).
        val participantIds =
            (
                input.participantUserIds.map { it.value } +
                    input.createdBy.value + listOfNotNull(input.payerUserId?.value)
            ).distinct()
        val participants =
            participantIds.map { uid ->
                BillParticipantEntity(
                    id = participantId(expenseId, uid),
                    expenseId = expenseId,
                    groupId = input.groupId.value,
                    userId = uid,
                    createdAt = now,
                    updatedAt = now,
                )
            }
        // One transaction: an expense carrying the whole bill total with no lines under it is not a state
        // any user action produces, and nothing surfaces it afterwards (R8).
        billWriteDao.createBill(expense, items, participants)
        materializeShares(expense, now) // no claims yet → no shares; tab fills in as people claim
        recordHistory(expenseId, input.groupId.value, HistoryEventType.CREATED, input.createdBy.value, now)
        analytics?.capture(
            AnalyticsEvents.BILL_CREATED,
            mapOf("item_count" to items.size, "group_id" to input.groupId.value),
        )
        return ExpenseId(expenseId).asOk()
    }

    override suspend fun editBill(
        expenseId: ExpenseId,
        input: EditBill,
    ): AppResult<Unit> {
        validate(input.title, input.items.map { it.quantity to it.lineTotalSubunits }, input.extras)?.let { return it }

        val existing = expenseDao.getById(expenseId.value)
        if (existing == null || existing.deletedAt != null) {
            return validationErr("expense", AppError.Validation.Reason.Required)
        }
        val now = clock.nowEpochMillis()
        val existingItems = expenseItemDao.getByExpense(expenseId.value)
        val existingParts = billParticipantDao.getByExpense(expenseId.value)
        input.opened?.let { opened ->
            if (opened.expense.unhidden() != existing.toDomain() ||
                opened.items.toSet() != existingItems.map { it.toView() }.toSet() ||
                opened.participants.map { it.userId.value }.toSet() != existingParts.map { it.userId }.toSet()
            ) return validationErr("stale", AppError.Validation.Reason.OutOfRange)
        }
        val byId = existingItems.associateBy { it.id }
        val desiredIds = input.items.mapNotNullTo(HashSet()) { it.id }

        // Identity-preserving item merge: a surviving line keeps its id, so claims pointing at it stay
        // valid; a removed line (and every claim on it) is tombstoned.
        val upserts =
            input.items.mapIndexed { index, item ->
                val current = item.id?.let { byId[it] }
                current?.copy(
                    label = item.label.trim(),
                    quantity = item.quantity,
                    unitPriceSubunits = perUnitSubunits(item.lineTotalSubunits, item.quantity),
                    lineTotalSubunits = item.lineTotalSubunits,
                    sortOrder = index,
                    updatedAt = now,
                    rowVersion = current.rowVersion + 1,
                ) ?: ExpenseItemEntity(
                    id = newId(),
                    expenseId = expenseId.value,
                    groupId = existing.groupId,
                    label = item.label.trim(),
                    quantity = item.quantity,
                    unitPriceSubunits = perUnitSubunits(item.lineTotalSubunits, item.quantity),
                    lineTotalSubunits = item.lineTotalSubunits,
                    sortOrder = index,
                    createdAt = now,
                    updatedAt = now,
                )
            }
        val removedItemIds = existingItems.filter { it.id !in desiredIds }.map { it.id }

        val amount = total(input.items.map { it.quantity to it.lineTotalSubunits }, input.extras)
        // Track F Zone 2: the bill's money value is the split. Advance the causal split_version whenever
        // anything money-relevant changed — the total (covers price/qty/extra/count changes), the payer,
        // the item set (add/remove/swap), or who's on the bill. Over-bumping is harmless (a re-apply);
        // under-bumping would let the merge drop a real split edit, so we err toward bumping.
        val newTitle = input.title.trim()
        val amountChanged = amount != existing.amountSubunits
        val payerChanged =
            input.payerUserId?.value != existing.payerUserId
        // Content diff, not just a count/add/remove heuristic: two offsetting line edits (line A +$5,
        // line B −$5) keep the count AND the bill total unchanged, so a size/amount check misses them and
        // the merge silently reverts the split (P0 #2). Compare each surviving line's (quantity, lineTotal).
        val existingActiveItems = existingItems.filter { it.deletedAt == null }
        val existingContent = existingActiveItems.associate { it.id to (it.quantity to it.lineTotalSubunits) }
        val itemsChanged =
            removedItemIds.isNotEmpty() ||
                input.items.any { it.id == null } ||
                input.items.size != existingActiveItems.size ||
                input.items.any { it.id != null && existingContent[it.id] != (it.quantity to it.lineTotalSubunits) }
        // Extras reshape the split even when they net to the same total (tax↔tip swap; tax +$5 / discount
        // +$5). Tax/gratuity split proportionally, tip evenly, discount negative-proportionally, so any
        // extras change is a split change regardless of the bill total.
        val extrasChanged =
            input.extras.taxSubunits != existing.taxSubunits ||
                input.extras.gratuitySubunits != existing.gratuitySubunits ||
                input.extras.tipSubunits != existing.tipSubunits ||
                input.extras.tipSplitMode.name != existing.tipSplitMode ||
                input.extras.discountSubunits != existing.discountSubunits ||
                input.extras.otherChargesSubunits != existing.otherChargesSubunits
        val participantsChanged =
            input.participantUserIds.isNotEmpty() &&
                run {
                    val desired = input.participantUserIds.mapTo(HashSet()) { it.value }
                    desired !=
                        billParticipantDao
                            .getByExpense(expenseId.value)
                            .filter { it.deletedAt == null }
                            .mapTo(HashSet()) { it.userId }
                }
        val splitChanged = amountChanged || payerChanged || itemsChanged || extrasChanged || participantsChanged
        val updated =
            existing.copy(
                title = newTitle,
                amountSubunits = amount,
                expenseDate = input.expenseDate,
                payerUserId = input.payerUserId?.value,
                taxSubunits = input.extras.taxSubunits,
                otherChargesSubunits = input.extras.otherChargesSubunits,
                tipSubunits = input.extras.tipSubunits,
                tipSplitMode = input.extras.tipSplitMode.name,
                gratuitySubunits = input.extras.gratuitySubunits,
                discountSubunits = input.extras.discountSubunits,
                status = ExpenseStatus.ACTIVE,
                updatedAt = now,
                rowVersion = existing.rowVersion + 1,
                titleUpdatedAt = if (newTitle != existing.title) now else existing.titleUpdatedAt,
                dateUpdatedAt = if (input.expenseDate != existing.expenseDate) now else existing.dateUpdatedAt,
                splitVersion = if (splitChanged) existing.splitVersion + 1 else existing.splitVersion,
                splitUpdatedBy = if (splitChanged) input.editedBy?.value else existing.splitUpdatedBy,
            )
        // Reconcile participants (only when the caller manages them — an empty set never wipes silently):
        // add the newly-selected, soft-delete the deselected, and preserve surviving rows' done stamp.
        var added = emptyList<BillParticipantEntity>()
        var removedParts = emptyList<BillParticipantEntity>()
        if (input.participantUserIds.isNotEmpty()) {
            val desired = input.participantUserIds.mapTo(HashSet()) { it.value }
            val activeParts = existingParts.filter { it.deletedAt == null }
            val activeUsers = activeParts.mapTo(HashSet()) { it.userId }
            val tombstoned = existingParts.filter { it.deletedAt != null }.associateBy { it.userId }
            // Someone taken off the bill and then put back gets their EXISTING row revived rather than a
            // second one: the id is deterministic, so a fresh insert would collide with the tombstone and
            // leave them off the bill. Their done stamp is cleared, since they have nothing claimed now.
            added =
                desired.filter { it !in activeUsers }.map { uid ->
                    tombstoned[uid]?.let { prior ->
                        prior.copy(deletedAt = null, doneAt = null, updatedAt = now, rowVersion = prior.rowVersion + 1)
                    } ?: BillParticipantEntity(
                        id = participantId(expenseId.value, uid),
                        expenseId = expenseId.value,
                        groupId = existing.groupId,
                        userId = uid,
                        createdAt = now,
                        updatedAt = now,
                    )
                }
            removedParts = activeParts.filter { it.userId !in desired }
        }
        val removal =
            if (!payerChanged || billWriteDao.livePaymentIds(expenseId.value).isEmpty()) {
                null
            } else {
                settlementDao?.planRemoval(
                    expenseId.value, input.removePayments.mapTo(HashSet()) { it.value }, input.editedBy?.value, now,
                ) ?: return validationErr("payer", AppError.Validation.Reason.OutOfRange)
            }
        // Every row above computed, none written: the whole edit lands as one transaction (R4). A removed
        // person's claims and portion slices go with their roster row in the same write, because a bill's
        // money derives from claims and not from the roster, so tombstoning only the roster takes someone
        // off the bill while they keep paying for their dishes. Units they held alone return to UNCLAIMED.
        val applied = billWriteDao.applyBillEdit(
            expected = existing,
            expectedItems = existingItems,
            expectedParticipants = existingParts,
            expectedServings = input.expectedServings,
            expense = updated,
            itemUpserts = upserts,
            removedItemIds = removedItemIds,
            addedParticipants = added,
            removedParticipantIds = removedParts.map { it.id },
            removedUserIds = removedParts.map { it.userId },
            ts = now,
            removal = removal,
        )
        if (!applied) return validationErr("stale", AppError.Validation.Reason.OutOfRange)
        materializeShares(updated, now)
        val detail = if (payerChanged) input.payerUserId?.let { "payer:${it.value}" } else null
        recordHistory(expenseId.value, existing.groupId, HistoryEventType.EDITED, input.editedBy?.value, now, detail)
        return AppResult.Ok(Unit)
    }

    override suspend fun setClaim(
        expenseId: ExpenseId,
        itemId: String,
        userId: UserId,
        quantity: Int,
    ): AppResult<Unit> {
        val expense = expenseDao.getById(expenseId.value)
        if (expense == null || expense.deletedAt != null) {
            return validationErr("expense", AppError.Validation.Reason.Required)
        }
        val now = clock.nowEpochMillis()
        val existing = itemClaimDao.getActiveClaim(itemId, userId.value)
        when {
            quantity <= 0 -> {
                existing?.let { itemClaimDao.softDeleteByIds(listOf(it.id), now) }
            }

            existing != null -> {
                itemClaimDao.upsert(
                    existing.copy(quantity = quantity, updatedAt = now, rowVersion = existing.rowVersion + 1),
                )
            }

            else -> {
                itemClaimDao.upsert(
                    ItemClaimEntity(
                        id = claimId(itemId, userId.value),
                        itemId = itemId,
                        expenseId = expenseId.value,
                        groupId = expense.groupId,
                        userId = userId.value,
                        quantity = quantity,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
        }
        // Solo-claiming a single unit takes you out of its shared split (the two are mutually exclusive
        // there). ALL portion memberships go, not an arbitrary one — the `(item_id, user_id, portion_id)`
        // key allows several at once.
        if (quantity > 0 && isSingleUnit(expenseId, itemId)) {
            val memberships = itemShareDao.getActiveShares(itemId, userId.value)
            if (memberships.isNotEmpty()) itemShareDao.softDeleteByIds(memberships.map { it.id }, now)
        }
        materializeShares(expense, now)
        return AppResult.Ok(Unit)
    }

    /** See [BillRepository.joinItem]. */
    override suspend fun joinItem(
        expenseId: ExpenseId,
        itemId: String,
        joinerUserId: UserId,
        portionId: String?,
        overClaimAck: Boolean,
    ): AppResult<Unit> {
        val gateway = joinItemGateway ?: return AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable))
        val expense = expenseDao.getById(expenseId.value)
        if (expense == null || expense.deletedAt != null) {
            return validationErr("expense", AppError.Validation.Reason.Required)
        }
        val now = clock.nowEpochMillis()
        val outcome =
            try {
                gateway.join(itemId, joinerUserId.value, portionId, now, overClaimAck)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message.orEmpty()
                return if ("OVERCLAIMED" in message) {
                    AppResult.Err(AppError.Backend(status = null, code = "OVERCLAIMED", detail = message))
                } else {
                    AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable, cause = e))
                }
            }
        applyJoinOutcomeLocally(expense, itemId, joinerUserId.value, outcome, now)
        materializeShares(expense, now)
        return AppResult.Ok(Unit)
    }

    /** Mirror [join_item_portion]'s canonical result into Room: the RPC is the single source of truth for
     *  WHO ended up in the portion, so adopt its member list wholesale rather than recomputing locally —
     *  and retire any local solo claim for a member the server just folded into the portion, since the
     *  RPC already did that conversion server-side.
     *
     *  [joinerUserId] is stamped as `added_by` on every row this creates, matching what the RPC wrote:
     *  the join was that person's action, including for the member whose solo claim was folded in. Using
     *  each member's own id here instead looked harmless but diverged from the server, and the next
     *  full-row push would have overwritten the server's attribution with it — losing the "joining a
     *  claim is attributed, and the person affected can remove you" property (spec §2.7). */
    private suspend fun applyJoinOutcomeLocally(
        expense: ExpenseEntity,
        itemId: String,
        joinerUserId: String,
        outcome: JoinItemPortionOutcome,
        now: Long,
    ) {
        val existing =
            itemShareDao
                .getByExpense(expense.id)
                .filter { it.itemId == itemId && it.portionId == outcome.portionId && it.deletedAt == null }
        val toRemove = existing.filter { it.userId !in outcome.members }.map { it.id }
        if (toRemove.isNotEmpty()) itemShareDao.softDeleteByIds(toRemove, now)
        for (uid in outcome.members) {
            if (existing.any { it.userId == uid }) continue
            itemShareDao.upsert(
                ItemShareEntity(
                    id = shareId(itemId, uid, outcome.portionId),
                    itemId = itemId,
                    expenseId = expense.id,
                    groupId = expense.groupId,
                    userId = uid,
                    portionId = outcome.portionId,
                    quantity = outcome.quantity,
                    addedBy = joinerUserId,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        val staleClaims =
            itemClaimDao
                .getByExpense(expense.id)
                .filter { it.itemId == itemId && it.deletedAt == null && it.userId in outcome.members }
                .map { it.id }
        if (staleClaims.isNotEmpty()) itemClaimDao.softDeleteByIds(staleClaims, now)
    }

    override suspend fun setPortion(
        expenseId: ExpenseId,
        itemId: String,
        portionId: String,
        memberIds: List<UserId>,
        quantity: Int,
        addedBy: UserId,
    ): AppResult<Unit> {
        val expense = expenseDao.getById(expenseId.value)
        if (expense == null || expense.deletedAt != null) {
            return validationErr("expense", AppError.Validation.Reason.Required)
        }
        val now = clock.nowEpochMillis()
        val targets = memberIds.mapTo(LinkedHashSet()) { it.value }
        val activeForItem = itemShareDao.getByExpense(expenseId.value).filter { it.itemId == itemId && it.deletedAt == null }
        val activeClaimsForItem = itemClaimDao.getByExpense(expenseId.value).filter { it.itemId == itemId && it.deletedAt == null }

        // The whole-line picker edits the one physical serving, including a web slot or an
        // old __all row. Keep the join RPC below for someone else's outstanding solo claim.
        if (portionId == "${itemId}__all" && isSingleUnit(expenseId, itemId) && activeClaimsForItem.isEmpty()) {
            val serving = if (quantity > 0) memberIds.distinct() else emptyList()
            return setServings(expenseId, itemId, listOf(serving), addedBy)
        }
        // Empty set or non-positive quantity removes the whole slice.
        if (targets.isEmpty() || quantity <= 0) {
            val ids = activeForItem.filter { it.portionId == portionId }.map { it.id }
            if (ids.isNotEmpty()) itemShareDao.softDeleteByIds(ids, now)
            materializeShares(expense, now)
            return AppResult.Ok(Unit)
        }
        // Drop this slice's former members who aren't in the target set any more.
        val dropped = activeForItem.filter { it.portionId == portionId && it.userId !in targets }.map { it.id }
        if (dropped.isNotEmpty()) itemShareDao.softDeleteByIds(dropped, now)
        // A target that needed the server-side claim conversion and couldn't get it. Everything that DID
        // apply still gets materialized below; these two only decide what we return.
        var joinFailure: Exception? = null
        var unjoinable = false
        for (uid in targets) {
            // A person CAN be in more than one portion of the same line now (per-serving assignment: the
            // same person may be solo on one serving and shared with someone else on another) — so unlike
            // the old single-portion-builder invariant, we only touch this portionId's row, never siblings.
            val here = activeForItem.firstOrNull { it.userId == uid && it.portionId == portionId }
            if (here != null) {
                if (here.quantity != quantity) {
                    itemShareDao.upsert(here.copy(quantity = quantity, updatedAt = now, rowVersion = here.rowVersion + 1))
                }
                continue
            }
            // uid is newly joining this portion. If someone ELSE already holds a solo claim on this same
            // item, writing uid's item_shares row locally while leaving that person's item_claims row
            // untouched would double-count them (their solo claim AND their new portion membership both
            // counted by assignedQuantityByItem) — and this device retiring their claim itself would
            // violate "claims are partitioned by user" (spec §5.3: "Jane may not write Mary's row"). Route
            // that conversion through the atomic server RPC; a fresh assignment with no colliding solo
            // claim has nothing to race against and stays local, same as before.
            val collidingClaim = activeClaimsForItem.firstOrNull { it.userId != uid }
            val gateway = joinItemGateway
            if (collidingClaim != null) {
                // No gateway (offline build / tests) means there is no safe way to make this particular
                // add: writing it locally is exactly the double-counting this branch exists to prevent.
                // Skip it and report, rather than silently writing the wrong row.
                if (gateway == null) {
                    unjoinable = true
                    continue
                }
                try {
                    // The screen already lets an assignment go over quantity (surfaced as OVERCLAIMED, never
                    // capped) — this is a deliberate, explicit re-assign, not the "+1 join" gesture the RPC's
                    // overclaim guard exists to protect, so acknowledge it up front.
                    val outcome = gateway.join(itemId, uid, portionId, now, overClaimAck = true)
                    applyJoinOutcomeLocally(expense, itemId, uid, outcome, now)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Leave uid unassigned locally rather than risk a half-converted claim, and REPORT it.
                    // Returning Ok here meant the caller ticked two people onto a line, one silently never
                    // arrived, and nothing on screen said so — the silent dead end AGENTS.md §7 forbids.
                    // Every other target still applies; only this one is reported as failed.
                    joinFailure = e
                }
                continue
            }
            // Retire uid's OWN solo claim on this line, if they had one. Their portion membership replaces
            // it; leaving both live counts them twice, in assignedQuantityByItem and in the money. This is
            // the same conversion join_item_portion does server-side, and it is a same-user write (the
            // person being assigned owns the row), so it needs no RPC — unlike the branch above, which
            // touches somebody else's claim.
            activeClaimsForItem.filter { it.userId == uid }.map { it.id }.let {
                if (it.isNotEmpty()) itemClaimDao.softDeleteByIds(it, now)
            }
            itemShareDao.upsert(
                ItemShareEntity(
                    id = shareId(itemId, uid, portionId),
                    itemId = itemId,
                    expenseId = expenseId.value,
                    groupId = expense.groupId,
                    userId = uid,
                    portionId = portionId,
                    quantity = quantity,
                    addedBy = addedBy.value,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        materializeShares(expense, now)
        // Partial success is still a failure to the person who tapped: they asked for a set of people on
        // this line and did not get it. The caller surfaces it; the successful targets are already saved.
        joinFailure?.let { return AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable, cause = it)) }
        if (unjoinable) return AppResult.Err(AppError.Network(AppError.Network.Kind.Unreachable))
        return AppResult.Ok(Unit)
    }

    override suspend fun setServings(
        expenseId: ExpenseId,
        itemId: String,
        servings: List<List<UserId>>,
        addedBy: UserId,
        expected: ServingSnapshot?,
    ): AppResult<Unit> {
        val expense = expenseDao.getById(expenseId.value)
        if (expense == null || expense.deletedAt != null) {
            return validationErr("expense", AppError.Validation.Reason.Required)
        }
        val now = clock.nowEpochMillis()
        // One quantity-1 portion per assigned serving slot; deterministic ids (#5) so re-slicing lands back
        // on the same rows and concurrent identical assignments converge instead of duplicating.
        val newPortions =
            servings.flatMapIndexed { index, memberIds ->
                if (memberIds.isEmpty()) return@flatMapIndexed emptyList()
                val portionId = "${itemId}__slot$index"
                memberIds.map { uid ->
                    ItemShareEntity(
                        id = shareId(itemId, uid.value, portionId),
                        itemId = itemId,
                        expenseId = expenseId.value,
                        groupId = expense.groupId,
                        userId = uid.value,
                        portionId = portionId,
                        quantity = 1,
                        addedBy = addedBy.value,
                        createdAt = now,
                        updatedAt = now,
                    )
                }
            }
        // Atomic teardown + rebuild of the item's claims + portions (#15). Shares re-derive after (they're a
        // self-healing materialization, not part of the atomic unit).
        if (!itemShareDao.setServings(itemId, newPortions, now, expected)) {
            return validationErr("stale", AppError.Validation.Reason.OutOfRange)
        }
        materializeShares(expense, now)
        return AppResult.Ok(Unit)
    }

    /** True when the item is a single-unit line (where individual claim and share are mutually exclusive). */
    private suspend fun isSingleUnit(
        expenseId: ExpenseId,
        itemId: String,
    ): Boolean = expenseItemDao.getByExpense(expenseId.value).firstOrNull { it.id == itemId }?.quantity == 1

    override suspend fun setParticipant(
        expenseId: ExpenseId,
        userId: UserId,
        included: Boolean,
    ): AppResult<Unit> {
        val expense =
            expenseDao.getById(expenseId.value)
                ?: return validationErr("expense", AppError.Validation.Reason.Required)
        val now = clock.nowEpochMillis()
        val existing = billParticipantDao.getActive(expenseId.value, userId.value)
        when {
            !included -> {
                existing?.let { billParticipantDao.softDeleteByIds(listOf(it.id), now) }
            }

            existing == null -> {
                billParticipantDao.upsert(
                    BillParticipantEntity(
                        id = participantId(expenseId.value, userId.value),
                        expenseId = expenseId.value,
                        groupId = expense.groupId,
                        userId = userId.value,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
        }
        materializeShares(expense, now)
        return AppResult.Ok(Unit)
    }

    override suspend fun markDone(
        expenseId: ExpenseId,
        userId: UserId,
        done: Boolean,
    ): AppResult<Unit> {
        val now = clock.nowEpochMillis()
        val existing = billParticipantDao.getActive(expenseId.value, userId.value)
        if (existing != null) {
            billParticipantDao.setDone(existing.id, if (done) now else null, now)
        } else if (done) {
            // Someone marking done who wasn't formally a participant (they still claimed) becomes one.
            val expense =
                expenseDao.getById(expenseId.value)
                    ?: return validationErr("expense", AppError.Validation.Reason.Required)
            billParticipantDao.upsert(
                BillParticipantEntity(
                    id = participantId(expenseId.value, userId.value),
                    expenseId = expenseId.value,
                    groupId = expense.groupId,
                    userId = userId.value,
                    doneAt = now,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        return AppResult.Ok(Unit)
    }

    // ── Web guests' menu changes + the leftover (WEB_CLAIM_SPEC.md §2.7, §3.9) ───────────────────
    // Both live in [BillPendingEdits] rather than inline: this file is a quarantined size offender
    // (ui/AGENTS.md), and undoing a guest's edit is a self-contained "restore, re-version, re-derive"
    // unit with no overlap with the claim writes above. The *apply* half is server-side, in
    // `apply_web_bill_edit` — the edge function has no auth.uid() and so cannot use merge_expense.

    override fun observePendingEdits(expenseId: ExpenseId): Flow<List<PendingBillEdit>> =
        pendingEdits?.observe(expenseId) ?: flowOf(emptyList())

    override suspend fun undoPendingEdit(
        editId: String,
        undoneBy: UserId,
    ): AppResult<Unit> =
        pendingEdits?.undo(editId, undoneBy)
            ?: validationErr("pendingEdit", AppError.Validation.Reason.Required)

    override suspend fun assignRemainder(
        expenseId: ExpenseId,
        memberIds: List<UserId>,
        addedBy: UserId,
    ): AppResult<Unit> = remainder.assign(expenseId, memberIds, addedBy)

    override fun observeUnresolvedBills(
        groupId: GroupId,
        viewer: UserId?,
    ): Flow<List<UnresolvedBill>> =
        combine(
            combine(expenseDao.observeByGroup(groupId.value), blockedIds) { rows, blocked -> rows to blocked },
            expenseItemDao.observeByGroup(groupId.value),
            itemClaimDao.observeByGroup(groupId.value),
            itemShareDao.observeByGroup(groupId.value),
            billParticipantDao.observeByGroup(groupId.value),
        ) { (expenses, blocked), items, claims, shares, participants ->
            val itemsByExpense = items.groupBy { it.expenseId }
            val claimsByExpense = claims.groupBy { it.expenseId }
            val sharesByExpense = shares.groupBy { it.expenseId }
            val partsByExpense = participants.groupBy { it.expenseId }
            expenses
                .asSequence()
                .filter { it.splitMode == SPLIT_MODE_ITEMIZED }
                .mapNotNull { e ->
                    val its = itemsByExpense[e.id].orEmpty()
                    if (its.isEmpty()) return@mapNotNull null
                    val sharedRows = sharesByExpense[e.id].orEmpty()
                    val result =
                        splitBill(
                            its.map { BillItem(it.id, it.lineTotalSubunits, it.quantity) },
                            claimsByExpense[e.id].orEmpty().map { IndividualClaim(it.itemId, UserId(it.userId), it.quantity) },
                            sharedRows.toLegacyMembers(),
                            e.toExtras().toEngine(),
                            sharedPortions = sharedRows.toEnginePortions(),
                        )
                    val parts = partsByExpense[e.id].orEmpty()
                    val stillToClaim = parts.count { it.doneAt == null }
                    // Unresolved = a line still needs someone (unclaimed or over-claimed), or a participant
                    // hasn't marked done.
                    if (result.fullyResolved && stillToClaim == 0) return@mapNotNull null
                    UnresolvedBill(
                        expenseId = ExpenseId(e.id),
                        title = e.toShown(blocked).title,
                        currency = e.currency,
                        amountSubunits = e.amountSubunits,
                        unclaimedCount = result.unclaimedCount,
                        participantCount = parts.size,
                        stillToClaimCount = stillToClaim,
                        youNeedToClaim = viewer != null && parts.any { it.userId == viewer.value && it.doneAt == null },
                        youHavePicked =
                            viewer != null &&
                                (
                                    claimsByExpense[e.id].orEmpty().any { it.userId == viewer.value } ||
                                        sharedRows.any { it.userId == viewer.value }
                                ),
                        itemCount = result.items.size,
                        resolvedCount = result.items.count { it.status == ItemStatus.RESOLVED },
                    )
                }.toList()
        }

    /** Re-derive the bill's shares from its current items + claims + extras (see [BillMaterializer]). */
    private suspend fun materializeShares(
        expense: ExpenseEntity,
        now: Long,
    ) = materializer.materialize(expense, now)

    private suspend fun recordHistory(
        expenseId: String,
        groupId: String,
        type: HistoryEventType,
        actorUserId: String?,
        now: Long,
        detail: String? = null,
    ) {
        val dao = historyEventDao ?: return
        // The bill editor auto-saves while the user types, so one sitting would otherwise log an "edited"
        // per pause (and a bill created by its first auto-save would log "edited" seconds later). Consecutive
        // writes by the same person within the window read as the one action they are.
        if (type == HistoryEventType.EDITED && detail == null) {
            val last = dao.latestForExpense(expenseId)
            if (last != null &&
                (last.type == HistoryEventType.EDITED.name || last.type == HistoryEventType.CREATED.name) &&
                last.actorUserId == actorUserId &&
                now - last.createdAt < EDIT_HISTORY_COALESCE_MS
            ) {
                return
            }
        }
        dao.upsert(
            HistoryEventEntity(
                id = newId(),
                expenseId = expenseId,
                groupId = groupId,
                actorUserId = actorUserId,
                type = type.name,
                detail = detail,
                createdAt = now,
            ),
        )
    }

    /**
     * Title required; at least one line; every line a positive quantity and non-negative line total; and
     * the two total rules, which need [extras] and which is why this takes them.
     *
     * The total rules themselves live in `domain/expense/BillTotal.kt` and are shared with the undo path
     * ([BillPendingEdits]), which used to carry a copy of the arithmetic and no validator at all (R13).
     */
    private fun validate(
        title: String,
        lines: List<Pair<Int, Long>>,
        extras: BillExtrasInput,
    ): AppResult<Nothing>? {
        val fieldErrors =
            buildMap {
                if (title.trim().isEmpty()) put("title", AppError.Validation.Reason.Required)
                when {
                    lines.isEmpty() -> {
                        put("items", AppError.Validation.Reason.Required)
                    }

                    lines.any { (qty, lineTotal) -> qty <= 0 || lineTotal < 0L } -> {
                        put("items", AppError.Validation.Reason.OutOfRange)
                    }

                    // Both problems report on `discount`, the only extra that can subtract.
                    billTotalProblem(lines.lineTotals(), extras) != null -> {
                        put("discount", AppError.Validation.Reason.OutOfRange)
                    }
                }
            }
        return if (fieldErrors.isEmpty()) null else AppError.Validation(fieldErrors).asErr()
    }

    private fun validationErr(
        field: String,
        reason: AppError.Validation.Reason,
    ): AppResult<Nothing> = AppError.Validation(mapOf(field to reason)).asErr()

    private fun total(
        lines: List<Pair<Int, Long>>,
        extras: BillExtrasInput,
    ): Long = billTotalSubunits(lines.lineTotals(), extras)
}

/** The line-total half of this file's `(quantity, lineTotal)` pairs — the only half the total rule reads. */
private fun List<Pair<Int, Long>>.lineTotals(): List<Long> = map { (_, lineTotal) -> lineTotal }

private fun ExpenseItemEntity.toView() = BillItemView(id, label, quantity, lineTotalSubunits, sortOrder)

private fun ItemClaimEntity.toView() = BillClaimView(id, itemId, UserId(userId), quantity)

private fun ItemShareEntity.toView() = BillShareView(id, itemId, UserId(userId), UserId(addedBy), portionId, quantity)

// toExtras / toEngine / toLegacyMembers (List<ItemShareEntity>) / toEnginePortions (List<ItemShareEntity>)
// are shared with SyncEngine's pull-side re-derivation, so they live in BillMaterializer.kt (internal).

private fun List<BillItemView>.toBillItems() = map { BillItem(it.id, it.lineTotalSubunits, it.quantity) }

private fun List<BillClaimView>.toIndividualClaims() = map { IndividualClaim(it.itemId, it.userId, it.quantity) }

// A line's sharing splits two ways: legacy rows (no portion) feed the old single all-leftover set; portioned
// rows group by portion_id into explicit slices (quantity is denormalised, so take the first row's).
private fun List<BillShareView>.toSharedMembers() = filter { it.portionId == null }.map { SharedMember(it.itemId, it.userId) }

private fun List<BillShareView>.toSharedPortions(): List<SharedPortion> =
    filter { it.portionId != null }
        .groupBy { it.itemId to it.portionId!! }
        .map { (key, rows) -> SharedPortion(key.first, key.second, rows.first().quantity, rows.map { it.userId }) }

/** Edits by one person closer together than this are one "edited" history entry (see recordHistory). */
private const val EDIT_HISTORY_COALESCE_MS = 10 * 60 * 1000L
