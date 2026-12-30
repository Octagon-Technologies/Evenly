@file:OptIn(io.ktor.utils.io.InternalAPI::class)

package app.splitevenly.data.remote.supabase

import app.splitevenly.data.upload.AccessTokenProvider
import app.splitevenly.domain.receipt.ReceiptOcrFile
import app.splitevenly.domain.receipt.ScanOutcome
import app.splitevenly.domain.receipt.SummaryOutcome
import app.splitevenly.platform.ConnectivityObserver
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReceiptOcrStreamTest {
    private class Engine : HttpClientEngineBase("ocr-fixture") {
        override val config = HttpClientEngineConfig()
        override val supportedCapabilities = setOf(HttpTimeoutCapability)
        val body = ByteChannel(autoFlush = true)
        var requests = 0
        var sent = ""
        var sentType = ""

        override suspend fun execute(data: HttpRequestData): HttpResponseData {
            requests++
            // `onUpload` wraps the body to count it, so it arrives as a channel to read.
            val content = data.body as OutgoingContent.ReadChannelContent
            sentType = content.contentType.toString()
            sent = content.readFrom().readRemaining().readByteArray().decodeToString()
            return HttpResponseData(
                HttpStatusCode.OK, GMTDate(), headersOf(HttpHeaders.ContentType, "application/x-ndjson"),
                HttpProtocolVersion.HTTP_1_1, body, callContext(),
            )
        }
    }

    private val pages = listOf(ReceiptOcrFile("RAW-PHOTO-BYTES".encodeToByteArray(), "image/jpeg"))
    private val summaryLine =
        """{"part":"summary","status":200,"body":{"configured":true,"summary":{"source":"receipt","total_subunits":664000}}}"""
    private val itemsLine =
        """{"part":"items","status":200,"body":{"configured":true,"verified":true,"receipt":{"currency":"KES","items":[{"label":"Juice","quantity":3,"line_total_subunits":165000}]}}}"""

    private fun ocr(engine: Engine) =
        ReceiptOcrHttp(HttpClient(engine) { install(HttpTimeout) }, ConnectivityObserver(), null, AccessTokenProvider { "token" })

    @Test
    fun oneUploadDeliversTheSummaryBeforeTheItems() = runBlocking {
        val engine = Engine()
        val summary = CompletableDeferred<SummaryOutcome>()
        val items = async { ocr(engine).extractWithSummary(pages, "g") { summary.complete(it) } }
        engine.body.writeStringUtf8(summaryLine + "\n")
        val read = withTimeout(10_000) { summary.await() }
        assertEquals(664000L, (read as SummaryOutcome.Read).summary.totalSubunits)
        assertTrue(items.isActive, "the items have not arrived yet")
        engine.body.writeStringUtf8(itemsLine + "\n")
        val scan = withTimeout(10_000) { items.await() }
        assertEquals("Juice", (scan as ScanOutcome.Success).draft.items.single().label)
        assertEquals(1, engine.requests)
        assertTrue(engine.sentType.startsWith("multipart/form-data"), engine.sentType)
        assertTrue("RAW-PHOTO-BYTES" in engine.sent, "the photo travels as raw bytes, not base64")
        assertTrue("name=\"mode\"" in engine.sent && "name=\"files\"" in engine.sent, "names must be quoted: ${engine.sent}")
    }

    @Test
    fun aRateLimitedReadAndADroppedStreamAreBothReported() = runBlocking {
        val engine = Engine()
        var summary: SummaryOutcome? = null
        engine.body.writeStringUtf8("""{"part":"summary","status":429,"body":{"error":"slow down"}}""" + "\n")
        engine.body.flushAndClose()
        val scan = withTimeout(10_000) { ocr(engine).extractWithSummary(pages, "g") { summary = it } }
        assertEquals(SummaryOutcome.Cooldown, summary)
        assertTrue(scan is ScanOutcome.Failed)
    }

    @Test
    fun aFirstDraftArrivesBeforeTheItemsAndAnUnknownPartIsSkipped() = runBlocking {
        val engine = Engine()
        val draft = CompletableDeferred<ScanOutcome.Success>()
        val items = async { ocr(engine).extractWithSummary(pages, "g", onDraft = { draft.complete(it) }) {} }
        engine.body.writeStringUtf8("""{"part":"later","status":200,"body":{}}""" + "\n")
        engine.body.writeStringUtf8(summaryLine + "\n")
        engine.body.writeStringUtf8(itemsLine.replace("\"items\",\"status\"", "\"draft\",\"status\"") + "\n")
        assertEquals("Juice", withTimeout(10_000) { draft.await() }.draft.items.single().label)
        assertTrue(items.isActive, "the full read has not arrived yet")
        engine.body.writeStringUtf8(itemsLine + "\n")
        assertTrue(withTimeout(10_000) { items.await() } is ScanOutcome.Success)
    }
}
