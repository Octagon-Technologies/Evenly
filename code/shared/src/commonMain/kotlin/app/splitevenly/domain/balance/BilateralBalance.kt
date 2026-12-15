package app.splitevenly.domain.balance

import app.splitevenly.core.id.UserId

/**
 * What [debtorUserId] owes [creditorUserId] in a single [currency], in that direction only.
 *
 * Always strictly positive: a direction with nothing outstanding never produces a [Debt].
 */
data class Debt(
    val debtorUserId: UserId,
    val creditorUserId: UserId,
    val currency: String,
    val amountSubunits: Long,
)

/**
 * Sums [shares] into one debt per (debtor, creditor, currency) direction: spec
 * 03-business-rules.md §2.2.
 *
 * This is the ledger's view, where a payment lands on one direction's shares. Anything a person reads
 * goes through [netByPair] first (D-02).
 */
fun buildDirectedBalances(shares: List<Share>): List<Debt> {
    val owedByDirection = linkedMapOf<Triple<String, UserId, UserId>, Long>()
    for (share in shares) {
        if (share.remainingSubunits <= 0L) continue
        if (share.payerUserId == share.participantUserId) continue
        val key = Triple(share.currency, share.payerUserId, share.participantUserId)
        owedByDirection[key] = (owedByDirection[key] ?: 0L) + share.remainingSubunits
    }
    return owedByDirection.map { (key, amount) ->
        val (currency, payer, participant) = key
        Debt(debtorUserId = participant, creditorUserId = payer, currency = currency, amountSubunits = amount)
    }
}

/**
 * The difference between two people, per currency: what every screen shows and what Settle asks for (D-02).
 * A pair that comes out even has no row.
 *
 * Only a pair's own two directions cancel. Triangles are never simplified and currencies never mix. The
 * scope is whatever [debts] holds: one group's debts net inside that group, several groups' net across them.
 */
fun netByPair(debts: List<Debt>): List<Debt> {
    val byPair = linkedMapOf<Pair<Set<UserId>, String>, MutableList<Debt>>()
    for (debt in debts) {
        if (debt.debtorUserId == debt.creditorUserId) continue
        byPair.getOrPut(setOf(debt.debtorUserId, debt.creditorUserId) to debt.currency) { mutableListOf() } += debt
    }
    return byPair.values.mapNotNull { pair ->
        val first = pair.first()
        val net = pair.sumOf { if (it.debtorUserId == first.debtorUserId) it.amountSubunits else -it.amountSubunits }
        when {
            net > 0L -> first.copy(amountSubunits = net)
            net < 0L -> Debt(first.creditorUserId, first.debtorUserId, first.currency, -net)
            else -> null
        }
    }
}
