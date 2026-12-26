package app.splitevenly.domain.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.balance.Debt
import app.splitevenly.domain.balance.OutstandingItem
import app.splitevenly.domain.balance.Overpayment
import app.splitevenly.domain.expense.EditExpense
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.expense.ExpenseEditConflict
import app.splitevenly.domain.expense.ExpenseWithShares
import app.splitevenly.domain.expense.NewExpense
import kotlinx.coroutines.flow.Flow

/**
 * Expenses + their shares (06 §3.1). An expense and its shares are written in one Room transaction
 * with the denormalized status recomputed (02 §7.5, AC-INV-001/003). Reads are local-first `Flow`s;
 * writes are optimistic [AppResult] (server push deferred to S-1).
 */
interface ExpenseRepository {

    /** The group feed: non-deleted expenses, newest first (U-3). */
    fun observeExpenses(groupId: GroupId): Flow<List<Expense>>

    /** A single expense with its shares, or null once deleted (the detail screen). */
    fun observeExpense(expenseId: ExpenseId): Flow<ExpenseWithShares?>

    /** True once the expense is deleted. False while it has simply not synced yet, which [observeExpense] can't tell apart. */
    fun observeExpenseDeleted(expenseId: ExpenseId): Flow<Boolean>

    /**
     * The group feed with each expense's shares attached, newest first — the input to the spending
     * tracker (per-participant "what you spent" needs each share's owed amount, F2).
     */
    fun observeExpensesWithShares(groupId: GroupId): Flow<List<ExpenseWithShares>>

    /**
     * Who owes whom in the group at the difference between the two (D-02), in the group's base currency
     * where a rate exists. For reading only: a payment lands on [observeOutstandingItems]' gross lines.
     */
    fun observeBalances(groupId: GroupId): Flow<List<Debt>>

    /**
     * Every outstanding line in the group (debtor still owes creditor on expense X) — the per-expense
     * breakdown behind the Balances rows and the one-page settle checklist. Each line is in its own
     * expense's currency; the caller filters to the counterparty + direction it's showing.
     */
    fun observeOutstandingItems(groupId: GroupId): Flow<List<OutstandingItem>>

    /**
     * Extra money between [viewer] and anyone else in the group that no bill has used yet, and whether it looks
     * like one payment recorded twice. Derived, so it clears as soon as a bill uses it, it is paid back, or the
     * payment is removed. A null viewer sees every pair.
     */
    fun observeOverpayments(groupId: GroupId, viewer: UserId?): Flow<List<Overpayment>>

    /** Add an expense + shares in one transaction. Rejects when `sum(shares) != amount` (AC-INV-001). */
    suspend fun addExpense(input: NewExpense): AppResult<Expense>

    /** Replace an expense's editable fields and share set (04 §2.3 `edit_expense`). */
    suspend fun editExpense(expenseId: ExpenseId, input: EditExpense): AppResult<Expense>

    /** Soft-delete an expense (04 §2.3 `delete_expense`); status becomes DELETED. */
    suspend fun deleteExpense(expenseId: ExpenseId): AppResult<Unit>

    /** Retired (Track F): the zone-aware merge no longer parks bilateral edit-collisions, so this is empty. */
    fun observeEditConflicts(groupId: GroupId): Flow<List<ExpenseEditConflict>>

    /**
     * Resolve a parked edit-collision. [useRejected] = false keeps the canonical version; true re-applies
     * the rejected payload as a fresh edit on top of the current version (a clean base, so it commits).
     */
    suspend fun resolveEditConflict(conflictId: String, useRejected: Boolean, resolvedBy: UserId?): AppResult<Unit>

    /**
     * Track F one-sided nudge: `true` when THIS device pushed a split edit that lost the causal guard
     * (the server kept its advanced split; ours was logged) and the author hasn't reviewed it yet. Drives
     * a dismissible "your change was superseded — review the current split?" banner on the expense.
     */
    fun observeSupersededNotice(expenseId: ExpenseId): Flow<Boolean>

    /** Dismiss the superseded-edit notice for [expenseId] (the user acknowledged it). */
    suspend fun dismissSupersededNotice(expenseId: ExpenseId)
}
