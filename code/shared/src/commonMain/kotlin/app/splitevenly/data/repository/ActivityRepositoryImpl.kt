package app.splitevenly.data.repository

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.asErr
import app.splitevenly.core.error.asOk
import app.splitevenly.core.id.CommentId
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.ReceiptId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.CommentDao
import app.splitevenly.data.db.dao.HistoryEventDao
import app.splitevenly.data.db.dao.PaymentProofDao
import app.splitevenly.data.db.dao.ReceiptDao
import app.splitevenly.data.db.dao.UserBlockDao
import app.splitevenly.data.db.entity.CommentEntity
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.PaymentProofEntity
import app.splitevenly.data.db.entity.ReceiptEntity
import app.splitevenly.data.remote.supabase.ReceiptStorage
import app.splitevenly.domain.activity.Comment
import app.splitevenly.domain.activity.HistoryEvent
import app.splitevenly.domain.activity.HistoryEventType
import app.splitevenly.domain.activity.PaymentProof
import app.splitevenly.domain.activity.Receipt
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.repository.ActivityRepository
import app.splitevenly.newId
import app.splitevenly.platform.extensionForMime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Local-first [ActivityRepository] (06 §3, §5.1). Comments + receipt rows + history events are written
 * to Room first (the [app.splitevenly.data.remote.supabase.SyncEngine] carries them up); receipt
 * *bytes* are the one artifact that can't live in the cache, so they go straight to Supabase Storage on
 * write via [receiptStorage]. When storage is unavailable (the offline stub-auth build) [receiptStorage]
 * is null and [addReceipt] returns a clear error rather than silently dropping the file.
 */
@OptIn(ExperimentalTime::class)
class ActivityRepositoryImpl(
    private val commentDao: CommentDao,
    private val receiptDao: ReceiptDao,
    private val historyDao: HistoryEventDao,
    private val auth: AuthSession,
    private val receiptStorage: ReceiptStorage? = null,
    private val clock: Clock = Clock.System,
    private val proofDao: PaymentProofDao? = null,
    // Drops photos added by people this account blocked. Null in unit tests.
    private val blockDao: UserBlockDao? = null,
) : ActivityRepository {
    private val blockedIds: Flow<List<String>> = blockDao?.observeBlockedIds()?.distinctUntilChanged() ?: flowOf(emptyList())

    // ── Comments ────────────────────────────────────────────────────────────
    override fun observeComments(expenseId: ExpenseId): Flow<List<Comment>> =
        commentDao.observeByExpense(expenseId.value).map { rows -> rows.map { it.toDomain() } }

    override suspend fun postComment(
        expenseId: ExpenseId,
        groupId: GroupId,
        body: String,
    ): AppResult<Comment> {
        val text = body.trim()
        if (text.isEmpty()) return AppError.Validation(mapOf("body" to AppError.Validation.Reason.Required)).asErr()
        val uid = auth.currentUserId.value ?: return notSignedIn()
        val now = clock.nowEpochMillis()
        val entity =
            CommentEntity(
                id = newId(),
                expenseId = expenseId.value,
                groupId = groupId.value,
                userId = uid.value,
                body = text,
                createdAt = now,
                updatedAt = now,
            )
        commentDao.upsert(entity)
        recordHistory(expenseId.value, groupId.value, HistoryEventType.COMMENTED, uid.value, null, now)
        return entity.toDomain().asOk()
    }

    override suspend fun deleteComment(commentId: CommentId): AppResult<Unit> {
        commentDao.softDelete(commentId.value, clock.nowEpochMillis())
        return AppResult.Ok(Unit)
    }

    // ── Receipts ────────────────────────────────────────────────────────────
    override fun observeHiddenReceiptCount(expenseId: ExpenseId): Flow<Int> =
        combine(receiptDao.observeByExpense(expenseId.value), blockedIds) { rows, blocked -> rows.count { it.uploadedBy in blocked } }

    override fun observeReceipts(expenseId: ExpenseId): Flow<List<Receipt>> =
        combine(receiptDao.observeByExpense(expenseId.value), blockedIds) { rows, blocked ->
            rows.filter { it.uploadedBy !in blocked }.map { it.toDomain() }
        }

    override suspend fun addReceipt(
        expenseId: ExpenseId,
        groupId: GroupId,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): AppResult<Receipt> {
        val storage =
            receiptStorage
                ?: return AppError.Network(AppError.Network.Kind.Offline).asErr()
        val uid = auth.currentUserId.value ?: return notSignedIn()
        if (bytes.isEmpty()) return AppError.Validation(mapOf("file" to AppError.Validation.Reason.Malformed)).asErr()

        val now = clock.nowEpochMillis()
        val receiptId = newId()
        // Object key groups objects by group/expense so a future per-group storage policy is trivial.
        val path = "${groupId.value}/${expenseId.value}/$receiptId.${extensionForMime(mimeType)}"
        val url =
            when (val uploaded = storage.upload(path, bytes, mimeType)) {
                is AppResult.Ok -> uploaded.value
                is AppResult.Err -> return uploaded
            }
        val entity =
            ReceiptEntity(
                id = receiptId,
                expenseId = expenseId.value,
                groupId = groupId.value,
                uploadedBy = uid.value,
                storagePath = path,
                url = url,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                createdAt = now,
                updatedAt = now,
            )
        receiptDao.upsert(entity)
        recordHistory(expenseId.value, groupId.value, HistoryEventType.RECEIPT_ADDED, uid.value, null, now)
        return entity.toDomain().asOk()
    }

    override suspend fun deleteReceipt(receiptId: ReceiptId): AppResult<Unit> {
        val existing = receiptDao.getById(receiptId.value)
        receiptDao.softDelete(receiptId.value, clock.nowEpochMillis())
        // Best-effort: free the Storage object too, but a failure here doesn't fail the local delete.
        if (existing != null) receiptStorage?.delete(existing.storagePath)
        return AppResult.Ok(Unit)
    }

    // ── Payment proofs ──────────────────────────────────────────────────────
    override fun observePaymentProofs(groupId: GroupId): Flow<Map<String, PaymentProof>> =
        proofDao?.observeByGroup(groupId.value)?.combine(blockedIds) { rows, blocked ->
            // Newest first from the DAO, so the first row per chain is the current screenshot. Dropped after
            // that pick: an older screenshot must not stand in for the hidden one.
            rows.groupBy { it.settlementId }.mapValues { (_, list) -> list.first() }.filterValues { it.uploadedBy !in blocked }.mapValues { (_, row) -> row.toDomain() }
        } ?: flowOf(emptyMap())

    override suspend fun removePaymentProof(proofId: String): AppResult<Unit> {
        val dao = proofDao ?: return AppResult.Ok(Unit)
        val existing = dao.getById(proofId)
        dao.softDelete(proofId, clock.nowEpochMillis())
        if (existing != null) receiptStorage?.delete(existing.storagePath)
        return AppResult.Ok(Unit)
    }

    // ── History ─────────────────────────────────────────────────────────────
    override fun observeHistory(expenseId: ExpenseId): Flow<List<HistoryEvent>> =
        historyDao.observeByExpense(expenseId.value).map { rows -> rows.mapNotNull { it.toDomainOrNull() } }

    private suspend fun recordHistory(
        expenseId: String,
        groupId: String,
        type: HistoryEventType,
        actorUserId: String?,
        detail: String?,
        now: Long,
    ) {
        historyDao.upsert(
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

    private fun notSignedIn(): AppResult<Nothing> = AppError.Validation(mapOf("user" to AppError.Validation.Reason.Required)).asErr()
}

private fun CommentEntity.toDomain(): Comment = Comment(CommentId(id), ExpenseId(expenseId), UserId(userId), body, createdAt)

private fun ReceiptEntity.toDomain(): Receipt =
    Receipt(ReceiptId(id), ExpenseId(expenseId), UserId(uploadedBy), storagePath, url, mimeType, sizeBytes, createdAt)

private fun HistoryEventEntity.toDomainOrNull(): HistoryEvent? {
    val parsed = HistoryEventType.entries.firstOrNull { it.name == type } ?: return null
    return HistoryEvent(id, ExpenseId(expenseId), actorUserId?.let { UserId(it) }, parsed, detail, createdAt)
}

private fun PaymentProofEntity.toDomain(): PaymentProof = PaymentProof(id, settlementId, UserId(uploadedBy), url, createdAt)
