package app.splitevenly.data.upload

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.error.asErr
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.time.nowEpochMillis
import app.splitevenly.data.db.dao.HistoryEventDao
import app.splitevenly.data.db.dao.PaymentProofDao
import app.splitevenly.data.db.dao.ReceiptDao
import app.splitevenly.data.db.dao.ReceiptUploadDao
import app.splitevenly.data.db.entity.HistoryEventEntity
import app.splitevenly.data.db.entity.PaymentProofEntity
import app.splitevenly.data.db.entity.ReceiptEntity
import app.splitevenly.data.db.entity.ReceiptUploadEntity
import app.splitevenly.domain.activity.HistoryEventType
import app.splitevenly.domain.activity.ReceiptUpload
import app.splitevenly.domain.activity.ReceiptUploadStatus
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.newId
import app.splitevenly.platform.ConnectivityObserver
import app.splitevenly.platform.ImageProcessor
import app.splitevenly.platform.NetworkStatus
import app.splitevenly.platform.PickedFile
import app.splitevenly.platform.ReceiptFileStore
import app.splitevenly.platform.ReceiptUploadScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * How many automatic attempts a failing upload gets before FAILED becomes terminal. Without a cap a
 * permanently-bad file (policy rejection, oversized, revoked key) re-uploads on every reconnect and
 * every WorkManager backoff, forever. A terminal FAILED row stays visible for a manual retry — which
 * resets the counter ([ReceiptUploadDao.resetForRetry]) — or a cancel.
 */
internal const val MAX_AUTO_RETRIES: Int = 5

/** Whether the background pipeline may (re-)claim this outbox row. See [MAX_AUTO_RETRIES]. */
internal fun ReceiptUploadEntity.isAutoRetryable(): Boolean =
    when (ReceiptUploadStatus.fromName(status)) {
        ReceiptUploadStatus.UPLOADING -> false

        // already in flight (e.g. an iOS native task)
        ReceiptUploadStatus.PENDING -> true

        ReceiptUploadStatus.FAILED -> retryCount < MAX_AUTO_RETRIES
    }

/**
 * The RECEIPT_ADDED history id, a pure function of the receipt id. Deterministic on purpose:
 * [ReceiptUploadManager.reportSuccess] re-runs when a crash landed the publish but not the outbox
 * delete, and a random id there would mint a duplicate feed row that syncs to everyone forever
 * (`expense_history` is append-only). Same-id re-runs upsert onto the same row instead.
 */
internal fun receiptAddedHistoryId(receiptId: String): String = "${receiptId}__receipt_added"

/**
 * A picked receipt that has been compressed and written to the sandbox but has no expense to belong to
 * yet. It carries everything [ReceiptUploadManager.attach] needs to build the outbox row later, so the
 * bytes are handled exactly once no matter how long the user spends in the editor.
 */
data class StagedReceipt(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val extension: String,
    val sizeBytes: Long,
    val localPath: String,
) {
    val isPdf: Boolean get() = mimeType.contains("pdf", ignoreCase = true)

    /** Coil model for the on-disk copy; null for a PDF, which needs the rasterizer instead. */
    val imageModel: String? get() = if (isPdf) null else "file://$localPath"
}

/**
 * The durable, resumable receipt-upload pipeline (D-22). Picked files are compressed, copied to the
 * app sandbox, and recorded in a **local-only** outbox; a platform [ReceiptUploadScheduler] then carries
 * the bytes to Storage in the background. This class owns every Room mutation along the way — it's the
 * single [ReceiptUploadDriver] both platforms report into — so success always means "synced receipt row
 * created + local copy cleaned up", and a crash/network-drop never loses or double-publishes a file.
 *
 * Resilience contract: the outbox row + sandbox file outlive the process; [bind] recovers any work
 * stranded by a kill and re-drains whenever connectivity returns; failures stay FAILED and retry whole.
 */
@OptIn(ExperimentalTime::class)
class ReceiptUploadManager(
    private val uploadDao: ReceiptUploadDao,
    private val receiptDao: ReceiptDao,
    private val historyDao: HistoryEventDao,
    private val fileStore: ReceiptFileStore,
    private val imageProcessor: ImageProcessor,
    private val scheduler: ReceiptUploadScheduler,
    private val http: ReceiptUploadHttp,
    private val auth: AuthSession,
    private val connectivity: ConnectivityObserver,
    private val tokens: AccessTokenProvider,
    private val clock: Clock = Clock.System,
    // Optional so existing tests construct the manager unchanged; production DI always passes it.
    private val proofDao: PaymentProofDao? = null,
) : ReceiptUploadDriver {
    // App-lifetime scope (mirrors SupabaseAuthSession's own scope). Created once; never cancelled.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // Self-bind on construction so leftover uploads from a prior session drain on launch — without
        // AuthSession having to depend on this manager (which would be a DI cycle).
        bind(scope)
    }

    /** Live pending/failed uploads for an expense, for the in-progress thumbnails + progress rings. */
    fun observe(expenseId: ExpenseId): Flow<List<ReceiptUpload>> =
        combine(uploadDao.observeByExpense(expenseId.value), auth.currentUserId) { rows, owner ->
            rows.filter { it.uploadedBy == owner?.value }.map { it.toDomain() }
        }

    /** Live pending/failed payment-proof uploads in a group, keyed by the payment's chain id. */
    fun observeProofUploads(groupId: GroupId): Flow<Map<String, ReceiptUpload>> =
        combine(uploadDao.observeProofsByGroup(groupId.value), auth.currentUserId) { rows, owner ->
            rows.filter { it.uploadedBy == owner?.value }.associate { row -> row.settlementId.orEmpty() to row.toDomain() }
        }

    /** Hook the pipeline into the app lifecycle: recover stranded work, drain once, re-drain on reconnect. */
    private fun bind(scope: CoroutineScope) {
        scheduler.bind(this)
        scope.launch {
            auth.currentUserId.collect { if (it != null) scheduler.schedule() }
        }
        scope.launch {
            // A row left UPLOADING by a killed process is stale — reset it so the next drain re-sends it
            // from the start (whole-file retry).
            uploadDao.resetStatus(ReceiptUploadStatus.UPLOADING.name, ReceiptUploadStatus.PENDING.name, clock.nowEpochMillis())
            scheduler.schedule()
        }
        scope.launch {
            connectivity.status.distinctUntilChanged().collect { status ->
                if (status == NetworkStatus.Online) scheduler.schedule()
            }
        }
    }

    /**
     * Queue [files] for upload against an expense that already exists. [stage] then [attach].
     */
    suspend fun enqueue(
        expenseId: ExpenseId,
        groupId: GroupId,
        files: List<PickedFile>,
    ): AppResult<Unit> = attach(expenseId, groupId, stage(files))

    /**
     * Compress [files] and copy them into the sandbox, without recording anything in the outbox.
     *
     * This is the half of the pipeline that needs no expense: the add-expense editor stages a receipt the
     * moment it is picked, so the user sees a real thumbnail while they are still filling in the form,
     * rather than a placeholder plus a promise. Nothing here touches the network or the DB, so abandoning
     * the editor costs only [discardStaged]. Runs off the caller's thread — decoding and re-encoding a
     * camera photo is tens of milliseconds of bitmap work, and every caller invokes it from a UI scope.
     */
    suspend fun stage(files: List<PickedFile>): List<StagedReceipt> =
        withContext(Dispatchers.Default) {
            files.mapNotNull { file ->
                if (file.bytes.isEmpty()) return@mapNotNull null
                val processed = imageProcessor.compress(file.bytes, file.mimeType)
                val id = newId()
                StagedReceipt(
                    id = id,
                    fileName = file.name,
                    mimeType = processed.mimeType,
                    extension = processed.extension,
                    sizeBytes = processed.bytes.size.toLong(),
                    localPath = fileStore.save(id, processed.extension, processed.bytes),
                )
            }
        }

    /**
     * Record [staged] receipts as PENDING against [expenseId] and kick the background pipeline. The bytes
     * are already on disk, so this is pure bookkeeping — nothing is re-compressed or copied twice.
     */
    suspend fun attach(
        expenseId: ExpenseId,
        groupId: GroupId,
        staged: List<StagedReceipt>,
    ): AppResult<Unit> {
        if (staged.isEmpty()) return AppResult.Ok(Unit)
        val uid = auth.currentUserId.value ?: return notSignedIn()
        val now = clock.nowEpochMillis()
        staged.forEach { receipt ->
            uploadDao.upsert(
                ReceiptUploadEntity(
                    id = receipt.id,
                    expenseId = expenseId.value,
                    groupId = groupId.value,
                    uploadedBy = uid.value,
                    fileName = receipt.fileName,
                    mimeType = receipt.mimeType,
                    storagePath = "${groupId.value}/${expenseId.value}/${receipt.id}.${receipt.extension}",
                    localPath = receipt.localPath,
                    sizeBytes = receipt.sizeBytes,
                    status = ReceiptUploadStatus.PENDING.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        scheduler.schedule()
        return AppResult.Ok(Unit)
    }

    /**
     * Queue [staged] as the screenshot for the payment chain [chainId] and kick the background pipeline.
     * Only the first file is used: a payment has one proof (docs/features/payment-proof.md); any other
     * staged copies are discarded. Any upload already queued for this chain is cancelled, so the newest
     * pick wins even before the earlier one landed.
     */
    suspend fun attachProof(
        chainId: String,
        groupId: GroupId,
        staged: List<StagedReceipt>,
    ): AppResult<Unit> {
        val proof = staged.firstOrNull() ?: return AppResult.Ok(Unit)
        discardStaged(staged.drop(1))
        val uid = auth.currentUserId.value ?: return notSignedIn()
        uploadDao.all().filter { it.settlementId == chainId }.forEach { cancel(it.id) }
        val now = clock.nowEpochMillis()
        uploadDao.upsert(
            ReceiptUploadEntity(
                id = proof.id,
                expenseId = "",
                settlementId = chainId,
                groupId = groupId.value,
                uploadedBy = uid.value,
                fileName = proof.fileName,
                mimeType = proof.mimeType,
                storagePath = "${groupId.value}/payments/$chainId/${proof.id}.${proof.extension}",
                localPath = proof.localPath,
                sizeBytes = proof.sizeBytes,
                status = ReceiptUploadStatus.PENDING.name,
                createdAt = now,
                updatedAt = now,
            ),
        )
        scheduler.schedule()
        return AppResult.Ok(Unit)
    }

    /** Delete sandbox copies that never reached [attach] (the editor was abandoned, or the user removed one). */
    suspend fun discardStaged(staged: List<StagedReceipt>) {
        withContext(Dispatchers.Default) { staged.forEach { fileStore.delete(it.localPath) } }
    }

    /**
     * [discardStaged] for a caller that is leaving composition. An editor disposed by system back has had
     * its own coroutine scope cancelled already, so the cleanup has to run on the manager's app-lifetime
     * scope or it never runs at all and the sandbox copy leaks for good.
     */
    fun discardStagedDetached(staged: List<StagedReceipt>) {
        if (staged.isEmpty()) return
        scope.launch { discardStaged(staged) }
    }

    /** Bytes of a staged file, for previewing a not-yet-attached PDF in the in-app viewer. */
    suspend fun readStaged(localPath: String): ByteArray? = fileStore.read(localPath)

    /** Re-queue a FAILED upload from the start, restoring the auto-retry budget (a tap re-arms). */
    suspend fun retry(id: String) {
        if (uploadDao.getById(id)?.uploadedBy != auth.currentUserId.value?.value) return
        uploadDao.resetForRetry(id, clock.nowEpochMillis())
        scheduler.schedule()
    }

    /** Abandon an upload: stop any transfer, drop the outbox row, and delete the sandbox copy. */
    suspend fun cancel(id: String) {
        val row = uploadDao.getById(id) ?: return
        if (row.uploadedBy != auth.currentUserId.value?.value) return
        scheduler.cancel(id)
        uploadDao.delete(id)
        fileStore.delete(row.localPath)
    }

    /**
     * Android worker entrypoint: drain the outbox over Ktor, sequentially. Returns true when nothing is
     * left to do (so the worker can report success); false means at least one upload still needs a retry.
     */
    suspend fun uploadAll(): Boolean {
        val tasks = claimPending()
        for (task in tasks) {
            val bytes = fileStore.read(task.localPath)
            if (bytes == null) {
                // The sandbox file vanished (shouldn't happen) — we can't recover the bytes, so drop it.
                reportFailure(task.id, "Local file missing")
                cancel(task.id)
                continue
            }
            var lastReported = 0L
            val result =
                http.upload(task, bytes) { sent ->
                    // Throttle DB writes: only persist progress on a meaningful jump or at completion.
                    if (sent - lastReported >= PROGRESS_STEP_BYTES || sent >= task.sizeBytes) {
                        lastReported = sent
                        reportProgress(task.id, sent)
                    }
                }
            when (result) {
                is AppResult.Ok -> reportSuccess(task.id)
                is AppResult.Err -> reportFailure(task.id, "Upload failed")
            }
        }
        // "Done" = nothing the pipeline would still auto-claim. Terminally FAILED rows (budget spent)
        // don't count — they wait for a manual retry/cancel, and rescheduling for them is the loop
        // this cap exists to stop.
        return uploadDao.all().none { it.isAutoRetryable() }
    }

    // ── ReceiptUploadDriver ───────────────────────────────────────────────────
    override suspend fun claimPending(): List<PreparedUpload> {
        val owner = auth.currentUserId.value?.value ?: return emptyList()
        val token = tokens.tokenFor(owner) ?: return emptyList() // not signed in / no session yet — try again later
        val now = clock.nowEpochMillis()
        return uploadDao
            .all()
            // Skip rows in flight (never double-send) and FAILED rows whose auto-retry budget is spent
            // (they wait for a manual retry, which resets the budget).
            .filter { it.uploadedBy == owner && it.isAutoRetryable() }
            .map { row ->
                uploadDao.updateStatus(row.id, ReceiptUploadStatus.UPLOADING.name, now)
                PreparedUpload(
                    id = row.id,
                    localPath = fileStore.resolve(row.localPath),
                    mimeType = row.mimeType,
                    sizeBytes = row.sizeBytes,
                    uploadUrl = ReceiptUploadEndpoints.uploadUrl(row.storagePath),
                    token = token,
                )
            }
    }

    override suspend fun reportProgress(
        id: String,
        bytesUploaded: Long,
    ) {
        uploadDao.updateProgress(id, bytesUploaded, clock.nowEpochMillis())
    }

    override suspend fun reportSuccess(id: String) {
        val row = uploadDao.getById(id) ?: return
        val now = clock.nowEpochMillis()
        if (row.uploadedBy != auth.currentUserId.value?.value) {
            uploadDao.updateStatus(id, ReceiptUploadStatus.PENDING.name, now)
            return
        }
        val chainId = row.settlementId
        if (chainId != null && proofDao != null) {
            publishProof(row, chainId, now)
            return
        }
        // Publish the real (synced) receipt row — this is what reaches peers via the sync engine.
        receiptDao.upsert(
            ReceiptEntity(
                id = row.id,
                expenseId = row.expenseId,
                groupId = row.groupId,
                uploadedBy = row.uploadedBy,
                storagePath = row.storagePath,
                url = ReceiptUploadEndpoints.publicUrl(row.storagePath),
                mimeType = row.mimeType,
                sizeBytes = row.sizeBytes,
                createdAt = now,
                updatedAt = now,
            ),
        )
        historyDao.upsert(
            HistoryEventEntity(
                // Deterministic (see receiptAddedHistoryId): a crash between this write and the outbox
                // delete re-runs the whole publish, and a random id here duplicated the feed row.
                id = receiptAddedHistoryId(row.id),
                expenseId = row.expenseId,
                groupId = row.groupId,
                actorUserId = row.uploadedBy,
                type = HistoryEventType.RECEIPT_ADDED.name,
                detail = null,
                createdAt = now,
            ),
        )
        uploadDao.delete(id)
        fileStore.delete(row.localPath)
    }

    /**
     * A proof's bytes landed: publish the synced `payment_proofs` row, then retire the chain's older proof.
     * In that order, so a crash in between leaves two proofs (the newest shown) rather than none.
     */
    private suspend fun publishProof(
        row: ReceiptUploadEntity,
        chainId: String,
        now: Long,
    ) {
        val dao = proofDao ?: return
        dao.upsert(
            PaymentProofEntity(
                id = row.id,
                settlementId = chainId,
                groupId = row.groupId,
                uploadedBy = row.uploadedBy,
                storagePath = row.storagePath,
                url = ReceiptUploadEndpoints.publicUrl(row.storagePath),
                mimeType = row.mimeType,
                sizeBytes = row.sizeBytes,
                createdAt = now,
                updatedAt = now,
            ),
        )
        dao.liveForChain(chainId).filter { it.id != row.id }.forEach { dao.softDelete(it.id, now) }
        uploadDao.delete(row.id)
        fileStore.delete(row.localPath)
    }

    override suspend fun reportFailure(
        id: String,
        error: String?,
    ) {
        uploadDao.markFailed(id, ReceiptUploadStatus.FAILED.name, error, clock.nowEpochMillis())
    }

    private fun ReceiptUploadEntity.toDomain(): ReceiptUpload =
        ReceiptUpload(
            id = id,
            expenseId = expenseId,
            localPath = fileStore.resolve(localPath),
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            bytesUploaded = bytesUploaded,
            status = ReceiptUploadStatus.fromName(status),
            lastError = lastError,
            settlementId = settlementId,
        )

    private fun notSignedIn(): AppResult<Nothing> = AppError.Validation(mapOf("user" to AppError.Validation.Reason.Required)).asErr()

    private companion object {
        const val PROGRESS_STEP_BYTES = 16 * 1024L
    }
}
