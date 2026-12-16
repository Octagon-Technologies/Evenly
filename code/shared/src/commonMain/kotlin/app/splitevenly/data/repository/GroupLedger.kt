package app.splitevenly.data.repository

import app.splitevenly.core.time.localIsoDate
import app.splitevenly.data.db.dao.ShareDao
import app.splitevenly.data.db.projection.DebtRow
import app.splitevenly.data.db.projection.ExtraRow
import app.splitevenly.domain.settlement.ExtraMoney
import app.splitevenly.domain.settlement.ShareDebt
import app.splitevenly.domain.settlement.spreadExtra
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * What everyone in one group owes once extra money has been used. The only reader of `ShareDao.debts`: a screen
 * that took a raw remaining would disagree with the others as soon as someone paid ahead.
 */
internal class GroupLedger(
    /** Raw rows, oldest first. Their remaining is before extra; use [remaining]. */
    val debts: List<DebtRow>,
    extras: List<ExtraRow>,
) {
    private val spread =
        spreadExtra(
            debts.map {
                ShareDebt(
                    it.shareId,
                    it.groupId,
                    it.debtorUserId,
                    it.creditorUserId,
                    it.currency,
                    it.expenseDate,
                    it.expenseId,
                    it.remainingSubunits,
                )
            },
            extras.map {
                ExtraMoney(it.groupId, it.fromUserId, it.toUserId, it.currency, it.extraSubunits, localIsoDate(it.settledAt))
            },
        )

    /** Extra money no bill has used yet. */
    val extraLeft: List<ExtraMoney> = spread.left

    /** How much of each share extra money paid. */
    val coveredByShare: Map<String, Long> = spread.coveredByShare

    fun remaining(row: DebtRow): Long = spread.remainingByShare[row.shareId] ?: 0L

    /** The shares still owed, oldest first. */
    val open: List<DebtRow> = debts.filter { remaining(it) > 0L }

    /** Debtor and creditor pairs with money between them: the unit a person recognises ("3 balances"). */
    fun unsettledPairs(): Int =
        (open.map { it.debtorUserId to it.creditorUserId } + extraLeft.map { it.toUserId to it.fromUserId }).distinct().size
}

internal fun ShareDao.observeLedger(groupId: String): Flow<GroupLedger> =
    combine(observeDebts(groupId), observeExtras(groupId), ::GroupLedger)

internal suspend fun ShareDao.ledger(groupId: String): GroupLedger = GroupLedger(debts(groupId), extras(groupId))
