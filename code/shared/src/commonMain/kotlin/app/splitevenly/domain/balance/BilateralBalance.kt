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
 * 03-business-rules.md §2.2, principle D-02 ("never netted").
 *
 * Nothing nets, not even inside a pair: if Bob owes Tom $50 and Tom owes Bob $100, both debts come
 * back. Each figure is then exactly what settling that direction asks for, which a pairwise net is not
 * (the Nov 2026 tester round saw Balances say $50 while Settle asked for $100). Triangles and
 * currencies stay separate for the same reason.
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
