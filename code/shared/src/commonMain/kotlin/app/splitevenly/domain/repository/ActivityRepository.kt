package app.splitevenly.domain.repository

import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.CommentId
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.ReceiptId
import app.splitevenly.domain.activity.Comment
import app.splitevenly.domain.activity.HistoryEvent
import app.splitevenly.domain.activity.PaymentProof
import app.splitevenly.domain.activity.Receipt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * The activity that hangs off a single expense (06 §3, §5.1): its comment thread, attached receipts,
 * and the append-only history feed. Local-first like every repository — writes land in Room first and
 * the [app.splitevenly.data.remote.supabase.SyncEngine] carries them up; receipt *bytes* go to
 * Supabase Storage on write (the only artifact that can't live purely in the local cache).
 */
interface ActivityRepository {
    // ── Comments ────────────────────────────────────────────────────────────
    fun observeComments(expenseId: ExpenseId): Flow<List<Comment>>

    /** Post [body] as the current user; trims + rejects blank. [groupId] scopes the row for sync/RLS. */
    suspend fun postComment(
        expenseId: ExpenseId,
        groupId: GroupId,
        body: String,
    ): AppResult<Comment>

    suspend fun deleteComment(commentId: CommentId): AppResult<Unit>

    // ── Receipts ────────────────────────────────────────────────────────────
    fun observeReceipts(expenseId: ExpenseId): Flow<List<Receipt>>

    /** How many of the bill's photos [observeReceipts] left out because you blocked who added them. */
    fun observeHiddenReceiptCount(expenseId: ExpenseId): Flow<Int> = flowOf(0)

    /**
     * Upload a picked image/PDF to Storage and record it. The bytes are compressed (images) before
     * upload by the caller-supplied pipeline; here they are taken as-is. Returns the stored [Receipt].
     */
    suspend fun addReceipt(
        expenseId: ExpenseId,
        groupId: GroupId,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): AppResult<Receipt>

    suspend fun deleteReceipt(receiptId: ReceiptId): AppResult<Unit>

    // ── History ─────────────────────────────────────────────────────────────
    fun observeHistory(expenseId: ExpenseId): Flow<List<HistoryEvent>>

    /** A group's live payment proofs, keyed by payment chain id (the newest per chain). */
    fun observePaymentProofs(groupId: GroupId): Flow<Map<String, PaymentProof>>

    /** Take a payment's screenshot off (soft delete; the Storage object is freed best-effort). */
    suspend fun removePaymentProof(proofId: String): AppResult<Unit>
}
