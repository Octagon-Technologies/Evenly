package app.splitevenly.data.repository

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.asErr
import app.splitevenly.core.error.asOk
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.HistoryEventDao
import app.splitevenly.data.db.dao.SettlementDao
import app.splitevenly.data.db.dao.SettlementReplaceRefused
import app.splitevenly.data.db.dao.ShareDao
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.SettlementAllocationEntity
import app.splitevenly.data.db.entity.SettlementEntity
import app.splitevenly.data.db.projection.DebtRow
import app.splitevenly.data.db.projection.ShareExpenseRow
import app.splitevenly.domain.activity.HistoryEventType
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.domain.settlement.ConvertibleShare
import app.splitevenly.domain.settlement.CoveredPortion
import app.splitevenly.domain.settlement.BlockingPayment
import app.splitevenly.domain.settlement.ExpensePayment
import app.splitevenly.domain.settlement.NewSettlement
import app.splitevenly.domain.settlement.PaymentEditPreview
import app.splitevenly.domain.settlement.PaymentEditPreviewLine
import app.splitevenly.domain.settlement.PaymentEditRefusal
import app.splitevenly.domain.settlement.PaymentRespread
import app.splitevenly.domain.settlement.SettlementRecord
import app.splitevenly.domain.settlement.ShareBalance
import app.splitevenly.domain.settlement.allocateConverted
import app.splitevenly.domain.settlement.conversionSlack
import app.splitevenly.domain.settlement.allocateSameCurrency
import app.splitevenly.domain.settlement.isPaymentParty
import app.splitevenly.domain.settlement.respreadPayment
import app.splitevenly.newId
import app.splitevenly.platform.AnalyticsEvents
import app.splitevenly.platform.EvAnalytics
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Local-first [SettlementRepository] (03 §4.3.1, 04 §6.2). A payment is distributed across the
 * debtor→creditor outstanding shares oldest-first via the pure [allocateSameCurrency] allocator,
 * then applied atomically (write settlement + allocations, pay down shares, re-status expenses).
 * Same-currency only for MVP; cross-FX (03 §4.3.2) is v1.1. Server push is deferred to S-1.
 */
@OptIn(ExperimentalTime::class)
class SettlementRepositoryImpl(
    private val settlementDao: SettlementDao,
    private val shareDao: ShareDao,
    private val clock: Clock = Clock.System,
    // Optional activity log (F5). Null in unit tests => no history rows; production DI wires it.
    private val historyEventDao: HistoryEventDao? = null,
    // Analytics: null in unit tests; production DI passes AndroidAnalytics.
    private val analytics: EvAnalytics? = null,
) : SettlementRepository {
    override fun observeSettlements(groupId: GroupId): Flow<List<SettlementRecord>> =
        settlementDao.observeByGroup(groupId.value).map { rows -> rows.map { it.toDomain() } }

    override fun observeCoveredExpenseTitles(groupId: GroupId): Flow<Map<SettlementId, List<String>>> =
        settlementDao.observeCoveredTitlesByGroup(groupId.value).map { rows ->
            rows.groupBy({ SettlementId(it.settlementId) }, { it.title })
        }

    override suspend fun applySettlement(input: NewSettlement): AppResult<SettlementRecord> {
        val write = writeSettlement(input)
        return when (write) {
            is AppResult.Err -> {
                write
            }

            is AppResult.Ok -> {
                // One SETTLED activity-log row per expense this payment touched (no-op when the log isn't
                // wired). [detail] carries the amount as a raw token ("amt:<subunits>") so the UI formats it
                // in the expense's currency at render time — the repo stays free of currency-formatting.
                historyEventDao?.let { dao ->
                    write.value.appliedByExpense.forEach { (expenseId, applied) ->
                        dao.upsert(
                            HistoryEventEntity(
                                id = newId(),
                                expenseId = expenseId,
                                groupId = input.groupId.value,
                                actorUserId = input.createdBy.value,
                                type = HistoryEventType.SETTLED.name,
                                detail = "amt:$applied",
                                createdAt = write.value.settledAt,
                            ),
                        )
                    }
                }
                analytics?.capture(AnalyticsEvents.SETTLEMENT_APPLIED, mapOf("group_id" to input.groupId.value))
                write.value.record.asOk()
            }
        }
    }

    /**
     * The shared write core behind [applySettlement] and [editSettlement]: validate, allocate the payment
     * across the debtor→creditor outstanding shares (oldest-first, [NewSettlement.expenseId]-scoped when
     * set), then write the settlement + its allocations atomically. Shares are **not** mutated — remaining
     * derives on read. Returns the applied-per-expense breakdown so the caller logs the right activity row.
     */
    private suspend fun writeSettlement(input: NewSettlement): AppResult<WriteResult> {
        if (input.paymentAmountSubunits <= 0L) {
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        // Same-currency shares the debtor still owes the creditor, oldest first (03 §4.2). When scoped to a
        // single expense (the "Settle 'X'" sheet), restrict allocation to that expense's shares so a
        // *partial* payment pays down the expense the user is looking at — not the oldest outstanding one.
        if (input.extraSubunits !in 0L..input.paymentAmountSubunits || (input.extraSubunits > 0L && input.expenseId != null)) {
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        if (input.ratesToPayment.isNotEmpty() && input.extraSubunits > 0L) {
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        val forBills = input.paymentAmountSubunits - input.extraSubunits
        val selectedExpenseIds = input.expenseIds?.map { it.value }?.toSet()
        // Shares the debtor still owes the creditor, oldest first (03 §4.2): in the payment's currency, plus any
        // currency the payment carries a rate for. Scoped to one expense (the "Settle 'X'" sheet), a *partial*
        // payment pays down the expense on screen, not the oldest outstanding one.
        val payable = setOf(input.paymentCurrency) + input.ratesToPayment.keys
        val outstanding =
            payable
                .flatMap { outstandingForPair(input.groupId.value, input.fromUserId.value, input.toUserId.value, it) }
                // One currency keeps the ledger's own order; several are merged oldest first.
                .let { rows -> if (payable.size > 1) rows.sortedWith(compareBy<DebtRow> { it.expenseDate }.thenBy { it.expenseId }.thenBy { it.shareId }) else rows }
                .filter {
                    when {
                        input.expenseId != null -> it.expenseId == input.expenseId.value
                        selectedExpenseIds != null -> it.expenseId in selectedExpenseIds
                        else -> true
                    }
                }
        if (selectedExpenseIds != null && outstanding.mapTo(HashSet()) { it.expenseId } != selectedExpenseIds) {
            return validationErr("expenses", AppError.Validation.Reason.OutOfRange)
        }
        val convertible =
            outstanding.map {
                ConvertibleShare(it.shareId, it.currency, it.remainingSubunits, input.ratesToPayment[it.currency].takeIf { _ -> it.currency != input.paymentCurrency })
            }
        val slack = conversionSlack(convertible.mapNotNull { it.rate })
        if (forBills > convertible.sumOf { it.remainingInPayment } + slack) {
            // PAYMENT_OVERALLOCATED (04 §2.2): more than is owed, and the payer wasn't told so.
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        val allocations = allocateConverted(forBills, convertible)
        // What the allocations leave over can only be rounding from converting shares one at a time; anything more
        // (cash too small to record in a share's currency) is refused here as the server would.
        if (forBills - allocations.sumOf { it.inPaymentSubunits } !in 0L..conversionSlack(allocations.mapNotNull { it.rate })) {
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        val currencyByShare = outstanding.associate { it.shareId to it.currency }
        val now = clock.nowEpochMillis()
        val settlementId = newId()
        val settlement =
            SettlementEntity(
                id = settlementId,
                groupId = input.groupId.value,
                fromUserId = input.fromUserId.value,
                toUserId = input.toUserId.value,
                paymentCurrency = input.paymentCurrency,
                paymentAmountSubunits = input.paymentAmountSubunits,
                paymentApp = input.paymentApp,
                deepLinkAttempted = input.deepLinkAttempted,
                deepLinkSucceeded = input.deepLinkSucceeded,
                settledAt = input.settledAt?.coerceAtMost(now) ?: now,
                notes = input.notes,
                createdBy = input.createdBy.value,
                createdAt = now,
                updatedAt = now,
                linkId = input.linkId,
                extraSubunits = input.extraSubunits,
            )
        val expenseIdByShare = outstanding.associate { it.shareId to it.expenseId }
        val allocationEntities =
            allocations.map { a ->
                SettlementAllocationEntity(
                    id = newId(),
                    settlementId = settlementId,
                    groupId = input.groupId.value,
                    shareId = a.shareId,
                    appliedAmountSubunits = a.appliedSubunits,
                    appliedCurrency = currencyByShare.getValue(a.shareId),
                    fxRateUsed = a.rate,
                    fxRateDate = a.rate?.let { input.rateDate },
                    createdAt = now,
                )
            }
        // How much of this payment landed on each expense — the audit-visible amount per activity row.
        val appliedByExpense =
            allocations
                .groupBy { expenseIdByShare[it.shareId] }
                .mapNotNull { (expenseId, allocs) -> expenseId?.let { it to allocs.sumOf { a -> a.inPaymentSubunits } } }
                .toMap()
        // Record the settlement + allocations — shares aren't touched; remaining derives from these. The
        // DAO re-checks against fresh in-txn state and refuses if a concurrent settlement already paid this
        // down (would over-apply, #9b); surface that as the same over-allocation validation error.
        if (!settlementDao.applySettlement(settlement, allocationEntities)) {
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        return WriteResult(settlement.toDomain(), appliedByExpense, now).asOk()
    }

    /** What [from] still owes [to] in one currency once extra money is used, oldest first. */
    private suspend fun outstandingForPair(
        groupId: String,
        from: String,
        to: String,
        currency: String,
    ): List<DebtRow> = outstandingForPair(shareDao.ledger(groupId), from, to, currency)

    private fun outstandingForPair(
        ledger: GroupLedger,
        from: String,
        to: String,
        currency: String,
    ): List<DebtRow> =
        ledger.open
            .filter { it.debtorUserId == from && it.creditorUserId == to && it.currency == currency }
            .map { it.copy(remainingSubunits = ledger.remaining(it)) }

    private data class WriteResult(
        val record: SettlementRecord,
        val appliedByExpense: Map<String, Long>,
        val settledAt: Long,
    )

    override fun observePaymentsForExpense(expenseId: ExpenseId): Flow<List<SettlementRecord>> =
        settlementDao.observeByExpense(expenseId.value).map { rows -> rows.map { it.toDomain() } }

    override fun observeExpensePayments(expenseId: ExpenseId): Flow<List<ExpensePayment>> =
        settlementDao.observePaymentsOnExpense(expenseId.value).map { rows ->
            rows.map { ExpensePayment(it.settlement.toDomain(), it.appliedHere, it.billCount) }
        }

    override suspend fun blockingPayments(expenseId: ExpenseId): List<BlockingPayment> {
        val here = settlementDao.liveOnExpense(expenseId.value).mapTo(HashSet()) { it.id }
        return settlementDao.livePaymentRows(expenseId.value).groupBy { it.linkId ?: it.id }.values.map { rows ->
            val lead = rows.first { it.id in here }
            // The opposite rows cancelled against these, so the cash can have gone either way.
            val net = rows.sumOf { if (it.fromUserId == lead.fromUserId) it.paymentAmountSubunits else -it.paymentAmountSubunits }
            BlockingPayment(
                ids = rows.mapTo(HashSet()) { SettlementId(it.id) },
                from = UserId(if (net < 0) lead.toUserId else lead.fromUserId),
                to = UserId(if (net < 0) lead.fromUserId else lead.toUserId),
                amountSubunits = abs(net),
                currency = lead.paymentCurrency,
                settledAt = lead.settledAt,
                paymentApp = lead.paymentApp,
                alsoFor = settlementDao.otherBillTitles(rows.map { it.id }, expenseId.value),
            )
        }
    }

    /**
     * Everything an edit is computed from, read once so the preview and the save agree. A netted payment is
     * several rows: [rows] are the ones the cash went through, and [cancelledSubunits] is what the opposite
     * rows cancelled against them. An edit only ever moves the cash, so those opposite rows stay as they are.
     */
    private class EditInputs(
        val rows: List<SettlementEntity>,
        val cancelledSubunits: Long,
        val portions: List<CoveredPortion>,
        val outstanding: List<ShareBalance>,
        val billByShare: Map<String, ShareExpenseRow>,
        /** Which row holds a share. Not the group: making one group out of bills can put two rows in it. */
        val rowByShare: Map<String, SettlementEntity>,
        val extraSubunits: Long,
        /** Some of it paid shares in another currency, at a rate stamped on the allocation. */
        val converted: Boolean = false,
    ) {
        val cashSubunits = rows.sumOf { it.paymentAmountSubunits } - cancelledSubunits
        val linked = rows.first().linkId != null
    }

    /**
     * The live rows of the payment [settlementId] belongs to. Limited to the ones [party] is in: a name linked
     * across groups can give the other person a row under an id that isn't theirs.
     */
    private suspend fun paymentRows(
        settlementId: SettlementId,
        party: String?,
    ): List<SettlementEntity> {
        val row = settlementDao.getById(settlementId.value)?.takeIf { it.deletedAt == null } ?: return emptyList()
        val link = row.linkId ?: return listOf(row)
        val person = party ?: row.createdBy
        return settlementDao.liveByLink(link).filter { it.id == row.id || isPaymentParty(it.fromUserId, it.toUserId, person) }
    }

    private suspend fun editInputs(
        settlementId: SettlementId,
        party: String?,
    ): AppResult<EditInputs> {
        val all = paymentRows(settlementId, party)
        if (all.isEmpty()) return validationErr("settlement", AppError.Validation.Reason.Required)
        val person = party ?: all.first().createdBy
        val (paid, received) = all.partition { it.fromUserId == person }
        val paidMore = paid.sumOf { it.paymentAmountSubunits } >= received.sumOf { it.paymentAmountSubunits }
        val rows = if (all.size == 1) all else if (paidMore) paid else received
        val allocations = rows.flatMap { settlementDao.allocationsForSettlement(it.id) }
        // Live remaining per share with this payment still applied: the room an increase has on top.
        val ledgers = rows.associate { it.groupId to shareDao.ledger(it.groupId) }
        val outstandingByGroup =
            rows.associate { row ->
                row.groupId to outstandingForPair(ledgers.getValue(row.groupId), row.fromUserId, row.toUserId, row.paymentCurrency)
            }
        // A share lowered since can't take back everything this payment put on it, so the excess is extra now.
        val overpaid = ledgers.values.flatMap { it.debts }.associate { it.shareId to -it.remainingSubunits }
        val shareIds = (allocations.map { it.shareId } + outstandingByGroup.values.flatten().map { it.shareId }).distinct()
        val billByShare = if (shareIds.isEmpty()) emptyMap() else settlementDao.shareExpenses(shareIds).associateBy { it.shareId }

        fun orderOf(shareId: String) = billByShare[shareId].let { "${it?.expenseDate.orEmpty()}|${it?.expenseId.orEmpty()}" }
        val portions =
            allocations.map { a ->
                CoveredPortion(
                    shareId = a.shareId,
                    expenseId = billByShare[a.shareId]?.expenseId.orEmpty(),
                    expenseOrder = orderOf(a.shareId),
                    appliedSubunits = (a.appliedAmountSubunits - (overpaid[a.shareId] ?: 0L).coerceAtLeast(0L)).coerceAtLeast(0L),
                )
            }
        val extra = rows.sumOf { it.extraSubunits } + allocations.sumOf { it.appliedAmountSubunits } - portions.sumOf { it.appliedSubunits }
        val outstanding =
            outstandingByGroup.values
                .flatten()
                .map { ShareBalance(it.shareId, it.currency, it.remainingSubunits) }
                // One group arrives oldest first already; several have to be put in date order together.
                .let { l -> if (outstandingByGroup.size > 1) l.sortedBy { orderOf(it.shareId) } else l }
        val rowById = rows.associateBy { it.id }
        val rowByShare =
            outstandingByGroup.flatMap { (group, l) -> l.map { it.shareId to rows.first { row -> row.groupId == group } } }.toMap() +
                allocations.associate { it.shareId to rowById.getValue(it.settlementId) }
        val cancelled = (all - rows.toSet()).sumOf { it.paymentAmountSubunits }
        val converted = all.any { row -> settlementDao.allocationsForSettlement(row.id).any { it.fxRateUsed != null } }
        return EditInputs(rows, cancelled, portions, outstanding, billByShare, rowByShare, extra, converted).asOk()
    }

    /** The edit in cash terms: what the opposite rows cancelled stays covered on top of [cashSubunits]. */
    private fun respread(
        inputs: EditInputs,
        cashSubunits: Long,
        scopeExpenseId: ExpenseId?,
    ): PaymentRespread {
        if (inputs.linked && scopeExpenseId != null) return PaymentRespread.Refused(PaymentEditRefusal.Linked, 0L)
        if (inputs.converted) return PaymentRespread.Refused(PaymentEditRefusal.Converted, 0L)
        val cancelled = inputs.cancelledSubunits
        // Checked here because adding the cancelled part would turn an empty amount into a positive one.
        val total = if (cashSubunits <= 0L) 0L else cashSubunits + cancelled
        return when (val r = respreadPayment(inputs.portions, inputs.outstanding, total, scopeExpenseId?.value, inputs.extraSubunits)) {
            is PaymentRespread.Ok -> r.copy(newTotalSubunits = r.newTotalSubunits - cancelled)
            is PaymentRespread.Refused -> r.copy(ceilingSubunits = (r.ceilingSubunits - cancelled).coerceAtLeast(0L))
        }
    }

    override suspend fun previewSettlementEdit(
        settlementId: SettlementId,
        newAmountSubunits: Long,
        scopeExpenseId: ExpenseId?,
        actor: UserId?,
    ): AppResult<PaymentEditPreview> {
        val inputs =
            when (val r = editInputs(settlementId, actor?.value)) {
                is AppResult.Err -> return r
                is AppResult.Ok -> r.value
            }
        val respread = respread(inputs, newAmountSubunits, scopeExpenseId)
        val before = inputs.portions.groupBy { it.shareId }.mapValues { (_, p) -> p.sumOf { it.appliedSubunits } }
        val after = (respread as? PaymentRespread.Ok)?.appliedByShare ?: before
        val lines =
            (before.keys + after.keys)
                .distinct()
                .mapNotNull { shareId ->
                    val bill = inputs.billByShare[shareId] ?: return@mapNotNull null
                    PaymentEditPreviewLine(
                        expenseId = ExpenseId(bill.expenseId),
                        title = bill.title,
                        expenseDate = bill.expenseDate,
                        beforeSubunits = before[shareId] ?: 0L,
                        afterSubunits = after[shareId] ?: 0L,
                    )
                }.sortedBy { it.expenseDate }
        return PaymentEditPreview(
            oldTotalSubunits = inputs.cashSubunits,
            newTotalSubunits = (respread as? PaymentRespread.Ok)?.newTotalSubunits ?: inputs.cashSubunits,
            lines = lines,
            extraSubunits = (respread as? PaymentRespread.Ok)?.extraSubunits ?: 0L,
            refusal = (respread as? PaymentRespread.Refused)?.reason,
            ceilingSubunits = (respread as? PaymentRespread.Refused)?.ceilingSubunits ?: 0L,
        ).asOk()
    }

    override suspend fun editSettlement(
        settlementId: SettlementId,
        newAmountSubunits: Long,
        actor: UserId?,
        scopeExpenseId: ExpenseId?,
        paymentApp: String?,
        settledAt: Long?,
    ): AppResult<SettlementRecord> {
        if (newAmountSubunits <= 0L) {
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        val inputs =
            when (val r = editInputs(settlementId, actor?.value)) {
                is AppResult.Err -> return r
                is AppResult.Ok -> r.value
            }
        // Only the two people in the payment. The server's `settlement_party_guard` refuses it as well;
        // checking here is what lets the sheet say so instead of queueing a push that can never land.
        if (actor != null && inputs.rows.any { !isPaymentParty(it.fromUserId, it.toUserId, actor.value) }) {
            return AppError.NotAuthorized.asErr()
        }
        val respread = respread(inputs, newAmountSubunits, scopeExpenseId)
        if (respread !is PaymentRespread.Ok) {
            // Over what's left on one bill (or a bill this payment never covered): refused before anything is
            // voided, so the original is never lost.
            return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        }
        // Void + re-record in ONE `replaceSettlements` transaction. Two separate writes left the payment
        // voided with no replacement after a crash between them: money actually paid became owed again.
        val now = clock.nowEpochMillis()
        val actorId = (actor ?: UserId(inputs.rows.first().createdBy)).value
        val appliedByRow = respread.appliedByShare.entries.groupBy { inputs.rowByShare[it.key]?.id }
        val newAllocations = mutableListOf<SettlementAllocationEntity>()
        // Extra stays on the row that had it, so editing the amount doesn't move it to another group.
        val extraRow = inputs.rows.maxWith(compareBy({ it.extraSubunits }, { it.paymentAmountSubunits }, { it.id })).id
        // A row whose bills all dropped out is voided without a replacement; the cash left is on the others.
        val replacements =
            inputs.rows.mapNotNull { existing ->
                val applied = appliedByRow[existing.id].orEmpty()
                val extra = if (existing.id == extraRow) respread.extraSubunits else 0L
                if (applied.isEmpty() && extra == 0L) return@mapNotNull null
                val newSettlementId = newId()
                applied.mapTo(newAllocations) { (shareId, amount) ->
                    SettlementAllocationEntity(
                        id = newId(),
                        settlementId = newSettlementId,
                        groupId = existing.groupId,
                        shareId = shareId,
                        appliedAmountSubunits = amount,
                        appliedCurrency = existing.paymentCurrency,
                        createdAt = now,
                    )
                }
                existing.copy(
                    id = newSettlementId,
                    paymentAmountSubunits = applied.sumOf { it.value } + extra,
                    extraSubunits = extra,
                    paymentApp = paymentApp ?: existing.paymentApp,
                    settledAt = settledAt?.coerceAtMost(now) ?: existing.settledAt,
                    createdBy = actorId,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1,
                    deletedAt = null,
                    // The chain's first payment: what the server's last-edit-wins rule groups replacements by.
                    originalSettlementId = existing.originalSettlementId ?: existing.id,
                )
            }
        val replaced =
            try {
                settlementDao.replaceSettlements(inputs.rows.map { it.id }, now, replacements, newAllocations)
            } catch (e: SettlementReplaceRefused) {
                // The in-transaction guard tripped (a payment landed mid-edit), so the void rolled back with
                // it and the original payment is intact.
                false
            }
        if (!replaced) return validationErr("amount", AppError.Validation.Reason.OutOfRange)
        logEdit(inputs, respread, actorId, now)
        return (replacements.firstOrNull { it.originalSettlementId == settlementId.value } ?: replacements.maxBy { it.paymentAmountSubunits })
            .toDomain()
            .asOk()
    }

    /**
     * One history row per bill whose money moved: "Bob changed Alice's payment $15.00 → $5.00", plus what now
     * lands on that bill. Token: edit:<oldTotal>:<newTotal>:<payer>:<newOnThisBill>.
     */
    private suspend fun logEdit(
        inputs: EditInputs,
        respread: PaymentRespread.Ok,
        actorId: String,
        now: Long,
    ) {
        val dao = historyEventDao ?: return
        val rowByBill = inputs.rowByShare.entries.associate { (share, row) -> inputs.billByShare[share]?.expenseId.orEmpty() to row }
        val beforeByBill = inputs.portions.groupBy { it.expenseId }.mapValues { (_, p) -> p.sumOf { it.appliedSubunits } }
        val afterByBill =
            respread.appliedByShare.entries
                .groupBy { inputs.billByShare[it.key]?.expenseId.orEmpty() }
                .mapValues { (_, e) -> e.sumOf { it.value } }
        (beforeByBill.keys + afterByBill.keys)
            .filter { it.isNotEmpty() && (beforeByBill[it] ?: 0L) != (afterByBill[it] ?: 0L) }
            .forEach { expenseId ->
                val row = rowByBill.getValue(expenseId)
                dao.upsert(
                    HistoryEventEntity(
                        id = newId(),
                        expenseId = expenseId,
                        groupId = row.groupId,
                        actorUserId = actorId,
                        type = HistoryEventType.SETTLEMENT_EDITED.name,
                        detail =
                            "edit:${inputs.cashSubunits}:${respread.newTotalSubunits}:" +
                                "${row.fromUserId}:${afterByBill[expenseId] ?: 0L}",
                        createdAt = now,
                    ),
                )
            }
    }

    override suspend fun voidSettlement(
        settlementId: SettlementId,
        actor: UserId?,
    ): AppResult<Unit> {
        val rows = paymentRows(settlementId, actor?.value)
        if (rows.isEmpty()) return validationErr("settlement", AppError.Validation.Reason.Required)
        if (actor != null && rows.any { !isPaymentParty(it.fromUserId, it.toUserId, actor.value) }) {
            return AppError.NotAuthorized.asErr()
        }
        // Soft-delete only: the allocations stay as history but drop out of the derived remaining (the
        // join filters non-voided settlements), so the paid-down amount is restored automatically.
        val now = clock.nowEpochMillis()
        settlementDao.voidSettlements(rows.map { it.id }, now)
        if (actor != null) rows.forEach { logRemoval(it, actor.value, now) }
        return AppResult.Ok(Unit)
    }

    private suspend fun logRemoval(
        row: SettlementEntity,
        actorId: String,
        now: Long,
    ) {
        val dao = historyEventDao ?: return
        val shareIds = settlementDao.allocationsForSettlement(row.id).map { it.shareId }
        val bills = if (shareIds.isEmpty()) emptyList() else settlementDao.shareExpenses(shareIds).map { it.expenseId }.distinct()
        bills.forEach { expenseId ->
            dao.upsert(
                HistoryEventEntity(
                    id = newId(),
                    expenseId = expenseId,
                    groupId = row.groupId,
                    actorUserId = actorId,
                    type = HistoryEventType.SETTLEMENT_REMOVED.name,
                    detail = "removed:${row.paymentAmountSubunits}:${row.fromUserId}",
                    createdAt = now,
                ),
            )
        }
    }

    private fun validationErr(
        field: String,
        reason: AppError.Validation.Reason,
    ): AppResult<Nothing> = AppError.Validation(mapOf(field to reason)).asErr()
}
