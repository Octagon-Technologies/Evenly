package app.splitevenly.data.upload

import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.GroupId
import app.splitevenly.data.auth.StubAuthSession
import app.splitevenly.data.db.EvenlyDatabase
import app.splitevenly.data.db.entity.ReceiptUploadEntity
import app.splitevenly.data.db.inMemoryTestDatabase
import app.splitevenly.domain.activity.ReceiptUploadStatus
import app.splitevenly.platform.ConnectivityObserver
import app.splitevenly.platform.ImageProcessor
import app.splitevenly.platform.ReceiptFileStore
import app.splitevenly.platform.ReceiptUploadScheduler
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/**
 * iOS can give the app a new container folder on an update, so the absolute path in an outbox row stops
 * existing although the photo moved along with the app. Every reader still has to find the photo, and a photo
 * that is really gone has to fail its upload: `NSURLSession` raises an exception for it that Kotlin cannot
 * catch, which used to end the app on every launch.
 */
class ReceiptUploadMovedContainerTest {
    private val files = ReceiptFileStore()
    private val photo = byteArrayOf(1, 2, 3, 4)

    // Never closed: the manager's app-lifetime scope outlives a test and would fail on a closed database.
    private lateinit var db: EvenlyDatabase
    private lateinit var auth: StubAuthSession

    @BeforeTest
    fun setUp() {
        db = inMemoryTestDatabase()
        auth = StubAuthSession(db.userDao())
    }

    @AfterTest
    fun tearDown() = files.delete(stalePath("jpg"))

    /** The path as a row saved it before the container moved. */
    private fun stalePath(ext: String) =
        "/var/mobile/Containers/Data/Application/4C758139-0000-4000-8000-000000000000/Documents/receipt_uploads/$ID.$ext"

    private suspend fun queue(settlementId: String? = null) {
        db.receiptUploadDao().upsert(
            ReceiptUploadEntity(
                id = ID,
                expenseId = if (settlementId == null) "e1" else "",
                settlementId = settlementId,
                groupId = "g1",
                uploadedBy = auth.signIn("Me").value,
                fileName = "receipt.jpg",
                mimeType = "image/jpeg",
                storagePath = "g1/e1/$ID.jpg",
                localPath = stalePath("jpg"),
                sizeBytes = photo.size.toLong(),
                status = ReceiptUploadStatus.PENDING.name,
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
    }

    private fun manager(tokens: AccessTokenProvider) =
        ReceiptUploadManager(
            uploadDao = db.receiptUploadDao(),
            receiptDao = db.receiptDao(),
            historyDao = db.historyEventDao(),
            fileStore = files,
            imageProcessor = ImageProcessor(),
            scheduler = ReceiptUploadScheduler(),
            http = ReceiptUploadHttp(HttpClient()),
            auth = auth,
            connectivity = ConnectivityObserver(),
            tokens = tokens,
        )

    @Test
    fun aPathFromTheOldContainer_stillReadsAndDeletesThePhoto() =
        runTest {
            val current = files.save(ID, "jpg", photo)

            assertContentEquals(photo, files.read(stalePath("jpg")))

            files.delete(stalePath("jpg"))
            assertNull(files.read(current))
        }

    @Test
    fun uploadsAndPreviews_getThePhotosCurrentPath() =
        runTest {
            val current = files.save(ID, "jpg", photo)
            queue()
            // Only the claim below gets a token, so the manager's own drain never sends this photo anywhere.
            val manager = manager { if (currentCoroutineContext()[CoroutineName] == CLAIM) "token" else null }

            assertEquals(current, manager.observe(ExpenseId("e1")).first().single().localPath)
            assertEquals(current, withContext(CLAIM) { manager.claimPending() }.single().localPath)
            assertContentEquals(photo, files.read(current))
        }

    @Test
    fun paymentProofPreviews_getThePhotosCurrentPath() =
        runTest {
            val current = files.save(ID, "jpg", photo)
            queue(settlementId = "chain1")
            val manager = manager { null }

            assertEquals(current, manager.observeProofUploads(GroupId("g1")).first().getValue("chain1").localPath)
        }

    @Test
    fun aMissingPhoto_failsItsUploadAndKeepsTheRow() =
        runTest {
            queue()
            manager { "token" }

            val failed =
                withContext(Dispatchers.Default) {
                    withTimeout(10.seconds) {
                        db.receiptUploadDao().observeByExpense("e1").first { rows ->
                            rows.single().status == ReceiptUploadStatus.FAILED.name
                        }
                    }
                }
            assertEquals("Local file missing", failed.single().lastError)
            assertNotNull(db.receiptUploadDao().getById(ID))
        }

    private companion object {
        const val ID = "moved-container-test"
        val CLAIM = CoroutineName("claim")
    }
}
