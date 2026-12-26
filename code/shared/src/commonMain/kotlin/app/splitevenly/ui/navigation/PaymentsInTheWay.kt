package app.splitevenly.ui.navigation

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.shortDate
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.ui.screen.expense.PaymentInTheWayUi
import app.splitevenly.ui.screen.expense.PaymentsInTheWayUi
import app.splitevenly.ui.screen.expense.SheetPersonUi
import app.splitevenly.ui.screen.expense.paymentMethodLabel

/** The sheet for changing [expenseId]'s payer or currency, or null when no payment stands in the way. */
internal suspend fun paymentsInTheWay(
    settlements: SettlementRepository,
    expenseId: ExpenseId,
    newPayer: UserId?,
    newCurrency: String?,
    viewer: UserId?,
    nameOf: (UserId) -> String,
): PaymentsInTheWayUi? {
    val blocking = settlements.blockingPayments(expenseId).ifEmpty { return null }

    fun person(id: UserId) = SheetPersonUi(id.value, nameOf(id), id == viewer)
    return PaymentsInTheWayUi(
        ids = blocking.flatMapTo(HashSet()) { p -> p.ids.map { it.value } },
        payments =
            blocking.map {
                PaymentInTheWayUi(
                    from = person(it.from),
                    to = person(it.to),
                    amountSubunits = it.amountSubunits,
                    currency = it.currency,
                    dateLabel = shortDate(it.settledAt),
                    method = paymentMethodLabel(it.paymentApp),
                    alsoFor = it.alsoFor,
                )
            },
        newPayer = newPayer?.let(::person),
        newCurrency = newCurrency,
    )
}
