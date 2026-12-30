package app.splitevenly.data.remote.supabase

import app.splitevenly.data.upload.AccessTokenProvider
import app.splitevenly.domain.receipt.ReceiptDraft
import app.splitevenly.domain.receipt.ReceiptDraftItem
import app.splitevenly.domain.receipt.ReceiptOcr
import app.splitevenly.domain.receipt.ReceiptOcrFile
import app.splitevenly.domain.receipt.ReceiptSource
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.domain.receipt.ScanOutcome
import app.splitevenly.domain.receipt.ScanTiming
import app.splitevenly.domain.receipt.SummaryOutcome
import app.splitevenly.domain.receipt.ReceiptTransfer
import io.ktor.client.plugins.onUpload
import app.splitevenly.domain.receipt.venueKindOf
import app.splitevenly.platform.ConnectivityObserver
import app.splitevenly.platform.ImageProcessor
import app.splitevenly.platform.NetworkStatus
import app.splitevenly.platform.isIOS
import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.coroutines.cancellation.CancellationException

/**
 * Calls the `extract-receipt` edge function (Claude vision OCR) over HTTP with the anon key. Every failure
 * mode is a distinct [ScanOutcome] the editor can surface: it pre-checks connectivity (so an offline scan
 * short-circuits to [ScanOutcome.Offline] without a doomed upload), reports [ScanOutcome.Unavailable] when
 * Supabase isn't configured, [ScanOutcome.NoReceiptFound] when the vision pass yields nothing usable, and
 * [ScanOutcome.Failed] on a network/server error. The manual-entry path stays reachable in every case.
 */
class ReceiptOcrHttp(
    private val http: HttpClient,
    private val connectivity: ConnectivityObserver,
    // Optional-ctor-dep pattern: production DI passes the real compressor; tests may omit it (raw bytes).
    private val imageProcessor: ImageProcessor? = null,
    // Supplies the signed-in user's access token so the server can identify the caller and enforce the
    // per-user OCR rate limit (P1 #11). Without it the server saw only the anon key, resolved no user, and
    // skipped the limit entirely — anyone with the shipped anon key got unlimited paid Claude-vision calls.
    private val accessTokenProvider: AccessTokenProvider? = null,
) : ReceiptOcr {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun extract(
        files: List<ReceiptOcrFile>,
        groupId: String?,
        onTransfer: (ReceiptTransfer) -> Unit,
    ): ScanOutcome {
        if (files.isEmpty()) return ScanOutcome.NoReceiptFound
        if (!SupabaseConfig.isConfigured) return ScanOutcome.Unavailable
        // Don't burn a doomed round-trip (or leave the user staring at a spinner) when there's no network.
        if (connectivity.status.first() == NetworkStatus.Offline) return ScanOutcome.Offline
        // Authenticate AS THE USER (not the anon key) so the server-side rate limit engages. No session ⇒
        // the server can't attribute the scan, so don't spend a paid call — surface Unavailable (P1 #11).
        val userToken = accessTokenProvider?.token() ?: return ScanOutcome.Unavailable
        return try {
            val response = post(files, groupId, mode = null, userToken, onTransfer).execute()
            scanOutcomeOf(response.status, response.bodyAsText())
        } catch (e: CancellationException) {
            // Never swallow structured-concurrency cancellation. The user tapping Cancel cancels
            // `scanJob` mid-request; catching it here let the (already cancelled) coroutine carry on
            // through the non-suspending tail — flipping the sheet from Idle to an error the user did
            // not cause, and counting every cancellation as a scan failure in the OCR funnel.
            throw e
        } catch (t: Throwable) {
            scanFailureOf(t)
        }
    }

    override suspend fun summarize(
        files: List<ReceiptOcrFile>,
        groupId: String?,
        onTransfer: (ReceiptTransfer) -> Unit,
    ): SummaryOutcome {
        if (files.isEmpty() || !SupabaseConfig.isConfigured) return SummaryOutcome.Unreadable
        if (connectivity.status.first() == NetworkStatus.Offline) return SummaryOutcome.Offline
        val userToken = accessTokenProvider?.token() ?: return SummaryOutcome.Unreadable
        return try {
            val response =
                post(files, groupId, mode = "summary", userToken, onTransfer).execute()
            summaryOutcomeOf(response.status, response.bodyAsText())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            summaryFailure()
        }
    }

    /** `mode: "both"`: the server streams each read back as its own JSON line when it finishes, and maybe a draft. */
    override suspend fun extractWithSummary(
        files: List<ReceiptOcrFile>,
        groupId: String?,
        onTransfer: (ReceiptTransfer) -> Unit,
        onDraft: (ScanOutcome.Success) -> Unit,
        onSummary: (SummaryOutcome) -> Unit,
    ): ScanOutcome {
        var summarized = false

        fun answer(summary: SummaryOutcome) {
            if (!summarized) onSummary(summary)
            summarized = true
        }

        val userToken = if (files.isEmpty() || !SupabaseConfig.isConfigured) null else accessTokenProvider?.token()
        ScanTiming.step("token ready")
        if (userToken == null) {
            answer(SummaryOutcome.Unreadable)
            return ScanOutcome.Unavailable
        }
        if (connectivity.status.first() == NetworkStatus.Offline) {
            answer(SummaryOutcome.Offline)
            return ScanOutcome.Offline
        }
        return try {
            post(files, groupId, mode = "both", userToken, onTransfer).execute { response ->
                ScanTiming.step("response headers ${response.status.value}")
                if (!response.status.isSuccess()) {
                    val raw = response.bodyAsText()
                    answer(summaryOutcomeOf(response.status, raw))
                    return@execute scanOutcomeOf(response.status, raw)
                }
                val body = response.bodyAsChannel()
                var items: ScanOutcome? = null
                while (items == null || !summarized) {
                    val line = body.readUTF8Line() ?: break
                    val part = json.decodeFromString<PartLine>(line)
                    ScanTiming.step("received ${part.part} ${part.status}")
                    val status = HttpStatusCode.fromValue(part.status)
                    when (part.part) {
                        "summary" -> answer(summaryOutcomeOf(status, part.body.toString()))
                        "draft" -> (scanOutcomeOf(status, part.body.toString()) as? ScanOutcome.Success)?.let(onDraft)
                        "items" -> items = scanOutcomeOf(status, part.body.toString())
                    }
                }
                answer(SummaryOutcome.Unreadable)
                items ?: ScanOutcome.Failed(reason = "network")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            answer(summaryFailure())
            scanFailureOf(t)
        }
    }

    private fun scanOutcomeOf(
        status: HttpStatusCode,
        raw: String,
    ): ScanOutcome {
        // The rate limit (P1 #11) turns the request away with a 429 BEFORE any vision call — a
        // distinct "you're not allowed right now" outcome, not a generic failure. Any other non-2xx
        // (400/502/503) is a real failure: the body is `{error: "..."}`, which doesn't match
        // ExtractResp's shape, so decode it separately rather than let ExtractResp's all-optional
        // fields silently default to a fake "no receipt found" success shape.
        if (!status.isSuccess()) {
            if (status == HttpStatusCode.TooManyRequests) return ScanOutcome.Blocked(reason = "rate_limited")
            val message = runCatching { json.decodeFromString<ErrorResp>(raw).error }.getOrNull()
            return ScanOutcome.Failed(message, reason = "server_${status.value}")
        }
        val resp = json.decodeFromString<ExtractResp>(raw)
        return when {
            !resp.configured -> ScanOutcome.Unavailable

            // The server's own is_receipt classifier decided this photo isn't a receipt at all (a
            // selfie, a ride-share summary, an unrelated screenshot) — short-circuited before any
            // Sonnet/Opus escalation, so this is always a single cheap call regardless of retries.
            resp.noReceipt -> ScanOutcome.NoReceiptFound

            resp.receipt == null || resp.receipt.items.isEmpty() -> ScanOutcome.NoReceiptFound

            else -> ScanOutcome.Success(resp.receipt.toDraft(resp.verified), scanId = resp.scanId)
        }
    }

    private fun summaryOutcomeOf(
        status: HttpStatusCode,
        raw: String,
    ): SummaryOutcome {
        if (status == HttpStatusCode.TooManyRequests) return SummaryOutcome.Cooldown
        if (!status.isSuccess()) return SummaryOutcome.Unreadable
        val result = json.decodeFromString<SummaryResp>(raw)
        return when {
            result.summary != null -> SummaryOutcome.Read(result.summary.toDomain())
            result.noReceipt -> SummaryOutcome.NotReceipt
            else -> SummaryOutcome.Unreadable
        }
    }

    private suspend fun scanFailureOf(t: Throwable): ScanOutcome {
        if (connectivity.status.first() == NetworkStatus.Offline) return ScanOutcome.Offline
        val reason =
            when (t) {
                is HttpRequestTimeoutException, is SocketTimeoutException, is ConnectTimeoutException -> "timeout"
                else -> "network"
            }
        return ScanOutcome.Failed(t.message, reason = reason)
    }

    private suspend fun summaryFailure(): SummaryOutcome =
        if (connectivity.status.first() == NetworkStatus.Offline) SummaryOutcome.Offline else SummaryOutcome.Unreadable

    // Downscale + re-encode each image (PDFs pass through). A raw phone-camera photo is several
    // MB and, once the server base64-encodes it for the model, blows past Anthropic vision's 5 MB/image limit, so the scan "just
    // fails" on real devices and never on the emulator. 2048px rather than the 1600 upload default keeps faint
    // thermal-receipt print legible. Off the caller's thread: every caller is a UI scope, and decoding a
    // full-size camera photo there froze the screen.
    private suspend fun compressed(files: List<ReceiptOcrFile>): List<ReceiptOcrFile> =
        withContext(Dispatchers.Default) {
            files.map { file ->
                imageProcessor?.compress(file.bytes, file.mimeType, maxDimension = 2048, quality = scanQuality)?.let { ReceiptOcrFile(it.bytes, it.mimeType) } ?: file
            }
        }

    // Bearer = the USER's token (so auth.getUser() resolves them and the per-user rate limit engages); apikey
    // stays the anon key, which is what the Supabase gateway checks to admit the request at all.
    private suspend fun post(
        files: List<ReceiptOcrFile>,
        groupId: String?,
        mode: String?,
        userToken: String,
        onTransfer: (ReceiptTransfer) -> Unit,
    ) = http.preparePost("${SupabaseConfig.URL}/functions/v1/extract-receipt") {
        // The function sends nothing until the model is done, and a receipt that fails to reconcile gets a
        // re-read and then a stronger model: 15 s is normal, longer is possible. OkHttp's default 10 s read
        // timeout dropped those scans on Android after the server had already produced a verified draft.
        timeout {
            requestTimeoutMillis = OCR_TIMEOUT_MS
            socketTimeoutMillis = OCR_TIMEOUT_MS
        }
        header("Authorization", "Bearer $userToken")
        header("apikey", SupabaseConfig.ANON_KEY)
        header("x-region", SupabaseConfig.DATABASE_REGION)
        ScanTiming.step("compress start, ${files.sumOf { it.bytes.size } / 1024} KB")
        val pages = compressed(files)
        ScanTiming.step("compress done, ${pages.sumOf { it.bytes.size } / 1024} KB")
        setBody(uploadBody(pages, groupId, mode))
        onTransfer(ReceiptTransfer.Sending)
        var quarter = -1L
        onUpload { sent, total ->
            val now = if (total == null || total == 0L) 0L else sent * 4 / total
            if (now > quarter) ScanTiming.step("upload ${sent / 1024}/${(total ?: 0) / 1024} KB")
            quarter = maxOf(quarter, now)
            if (total != null && sent >= total) onTransfer(ReceiptTransfer.Reading)
        }
    }
}

/**
 * The two encoders' scales differ: Apple's 80 writes files 1.3 to 2.4 times the size of Android's 80, which is
 * upload time for no extra legibility. Apple's 60 is about the same size as Android's 80.
 */
private val scanQuality = if (isIOS()) 60 else 80

/** The edge function's own wall-clock ceiling; waiting longer than the server can run gains nothing. */
private const val OCR_TIMEOUT_MS = 150_000L

/**
 * The photos as raw bytes: base64 in JSON made every upload a third bigger, which is seconds on a phone uplink.
 * [groupId] is analytics-only. [mode] "summary" is the quick read, "both" streams that and the itemized scan,
 * null is the itemized scan alone.
 */
private fun uploadBody(
    files: List<ReceiptOcrFile>,
    groupId: String?,
    mode: String?,
) = MultiPartFormDataContent(
    formData {
        groupId?.let { append(quoted("groupId"), it) }
        mode?.let { append(quoted("mode"), it) }
        files.forEachIndexed { i, file ->
            append(
                quoted("files"),
                file.bytes,
                Headers.build {
                    append(HttpHeaders.ContentType, file.mimeType)
                    append(HttpHeaders.ContentDisposition, "filename=\"page$i\"")
                },
            )
        }
    },
)

/** Ktor writes a plain name bare (`name=files`), and a strict multipart parser then rejects the whole upload. */
private fun quoted(name: String) = "\"$name\""

/** One line of a "both" reply: the status and body that read would have had as its own request. */
@Serializable
private class PartLine(
    val part: String,
    val status: Int,
    val body: JsonElement,
)

@Serializable
private class SummaryResp(
    val noReceipt: Boolean = false,
    val summary: SummaryDto? = null,
)

@Serializable
private class SummaryDto(
    val source: String? = null,
    @SerialName("merchant_name") val merchantName: String? = null,
    @SerialName("expense_kind") val expenseKind: String? = null,
    val category: String? = null,
    @SerialName("printed_time") val printedTime: String? = null,
    @SerialName("printed_date") val printedDate: String? = null,
    @SerialName("total_subunits") val totalSubunits: Long = 0,
    val currency: String? = null,
    @SerialName("short_title") val shortTitle: String? = null,
) {
    fun toDomain() =
        ReceiptSummary(
            source = ReceiptSource.entries.firstOrNull { it.name.equals(source, ignoreCase = true) } ?: ReceiptSource.OTHER,
            merchantName = merchantName,
            kind = venueKindOf(expenseKind),
            categoryKey = category,
            printedTime = printedTime,
            printedDate = printedDate,
            totalSubunits = totalSubunits.coerceAtLeast(0),
            currency = currency,
            shortTitle = shortTitle,
        )
}

@Serializable
private class ExtractResp(
    val configured: Boolean = true,
    val receipt: RcptDto? = null,
    // True unless no tier produced a draft whose server-side sum matched the receipt's printed total —
    // absent (defaults true) on a normal single-tier success response.
    val verified: Boolean = true,
    // The server's is_receipt classifier decided this isn't a receipt photo at all — short-circuited
    // before any escalation, so `receipt` is absent on this response.
    val noReceipt: Boolean = false,
    // The server's id for this scan (Plan A). Nullable/absent until that side deploys; attached to
    // scan_completed as an analytics property only when present.
    val scanId: String? = null,
)

/** The shape of a non-2xx response body — `{"error": "..."}` per the edge function's `json()` helper. */
@Serializable
private class ErrorResp(
    val error: String? = null,
)

@Serializable
private class RcptDto(
    val currency: String = "USD",
    val items: List<ItemDto> = emptyList(),
    @SerialName("tax_subunits") val tax: Long = 0,
    @SerialName("gratuity_subunits") val gratuity: Long = 0,
    @SerialName("tip_subunits") val tip: Long = 0,
    @SerialName("discount_subunits") val discount: Long = 0,
    @SerialName("other_charges_subunits") val otherCharges: Long = 0,
    @SerialName("detected_total_subunits") val detectedTotal: Long = 0,
    @SerialName("merchant_name") val merchantName: String? = null,
    @SerialName("venue_kind") val venueKind: String? = null,
    @SerialName("printed_time") val printedTime: String? = null,
    @SerialName("printed_date") val printedDate: String? = null,
) {
    fun toDraft(verified: Boolean) =
        ReceiptDraft(
            currency = currency,
            items = items.map { ReceiptDraftItem(it.label, it.quantity.coerceAtLeast(1), it.lineTotal) },
            taxSubunits = tax,
            gratuitySubunits = gratuity,
            tipSubunits = tip,
            discountSubunits = discount,
            otherChargesSubunits = otherCharges,
            detectedTotalSubunits = detectedTotal,
            verified = verified,
            merchantName = merchantName,
            venueKind = venueKindOf(venueKind),
            printedTime = printedTime,
            printedDate = printedDate,
        )
}

@Serializable
private class ItemDto(
    val label: String = "",
    val quantity: Int = 1,
    @SerialName("line_total_subunits") val lineTotal: Long = 0,
)
