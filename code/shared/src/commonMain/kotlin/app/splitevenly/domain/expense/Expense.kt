package app.splitevenly.domain.expense

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId

/**
 * Domain view of an expense (02 §3.7). [amountSubunits] is always positive (a refund's meaning is
 * carried by `kind` + participants, not a sign). [expenseDate] is the local calendar date as an
 * ISO-8601 string ("YYYY-MM-DD"). [status] is ACTIVE or DELETED only — settlement state is derived
 * on read, never stored (see [app.splitevenly.data.db.entity.ExpenseEntity]).
 */
data class Expense(
    val id: ExpenseId,
    val groupId: GroupId,
    val title: String,
    val amountSubunits: Long,
    val currency: String,
    val expenseDate: String,
    val payerUserId: UserId?,
    val splitMode: String,
    val status: String,
    val notes: String?,
    val categoryId: String? = null,
    val createdBy: UserId,
    val createdAt: Long,
    val rowVersion: Long,
    /**
     * The bill's real name when [title] is hidden because its author is blocked, else null. Anything that
     * WRITES the name (an edit, a rename, a share message) reads [realTitle], or it would rename the bill.
     */
    val hiddenTitle: String? = null,
) {
    val realTitle: String get() = hiddenTitle ?: title

    /** As stored, for comparing against a fresh read. */
    fun unhidden(): Expense = if (hiddenTitle == null) this else copy(title = hiddenTitle, hiddenTitle = null)
}

/**
 * One participant's portion of an expense (02 §3.8). [remainingSubunits] is what is still unpaid.
 *
 * The raw split inputs are carried through from persistence so the split editor can be re-rendered on
 * edit without recomputing: exactly one of [shareUnits]/[sharePercentage]/[shareExactSubunits] is
 * non-null for the SHARE/PERCENT/EXACT modes respectively; all three are null for an EVEN split.
 */
data class ExpenseShare(
    val id: String,
    val userId: UserId,
    val owedSubunits: Long,
    val remainingSubunits: Long,
    /** The part of this share that money paid ahead covers, with no payment recorded on the bill itself. */
    val coveredSubunits: Long = 0L,
    val shareUnits: Int? = null,
    val sharePercentage: Double? = null,
    val shareExactSubunits: Long? = null,
)

/** An expense with its participant shares — the detail view (05 §4). */
data class ExpenseWithShares(
    val expense: Expense,
    val shares: List<ExpenseShare>,
)

/**
 * One participant's owed amount for a new/edited expense. The caller (a use case / the split editor)
 * has already run the allocator (03 §1.2); the repository only persists the result and enforces the
 * sum invariant (AC-INV-001).
 *
 * The raw split inputs are preserved so the split editor can be re-rendered without recomputing:
 * exactly one of [shareUnits]/[sharePercentage]/[shareExactSubunits] is non-null for the SHARE/PERCENT/
 * EXACT modes respectively; all three are null for an EVEN split.
 */
data class NewShare(
    val userId: UserId,
    val owedSubunits: Long,
    val shareUnits: Int? = null,
    val sharePercentage: Double? = null,
    val shareExactSubunits: Long? = null,
)

/** Input to add an expense in one transaction (04 §2.3 `add_expense`). */
data class NewExpense(
    val groupId: GroupId,
    val title: String,
    val amountSubunits: Long,
    val currency: String,
    val expenseDate: String,
    val payerUserId: UserId?,
    val splitMode: String,
    val createdBy: UserId,
    val shares: List<NewShare>,
    val notes: String? = null,
    val categoryId: String? = null,
    // Analytics-only: true when the items came from a completed receipt scan, never persisted.
    // Feeds `expense_added`'s `entry_method` property (ExpenseRepositoryImpl.addExpense).
    val fromScan: Boolean = false,
)

/**
 * Input to edit an expense (04 §2.3 `edit_expense`). Replaces the editable fields and the full share
 * set. MVP assumes the expense carries no prior settlement allocations when edited; reconciling an
 * edit against existing settlements is a server/sync concern (S-1).
 */
data class EditExpense(
    val title: String,
    val amountSubunits: Long,
    val currency: String,
    val expenseDate: String,
    val payerUserId: UserId?,
    val splitMode: String,
    val shares: List<NewShare>,
    val notes: String? = null,
    val categoryId: String? = null,
    /** Who is performing the edit — recorded on the expense's activity log. Null = unattributed. */
    val editedBy: UserId? = null,
    /** Snapshot the editor actually opened. A fresh read at Save cannot identify a stale draft. */
    val opened: ExpenseWithShares? = null,
    /**
     * The payments the editor agreed to remove so the payer or currency can change. The edit is refused with
     * "payer" or "currency" while the bill has a live payment this misses, and ignored when neither changes.
     */
    val removePayments: Set<SettlementId> = emptySet(),
)
