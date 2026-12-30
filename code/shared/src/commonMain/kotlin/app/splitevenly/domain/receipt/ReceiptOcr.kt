package app.splitevenly.domain.receipt

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** A structured, EDITABLE draft of a receipt produced by OCR — amounts in integer minor units. */
data class ReceiptDraft(
    val currency: String,
    val items: List<ReceiptDraftItem>,
    val taxSubunits: Long,
    val gratuitySubunits: Long,
    val tipSubunits: Long,
    val discountSubunits: Long,
    // Printed charges with no other slot (delivery fee, bottle deposit, card surcharge). Before this
    // existed the extractor folded them into gratuity to keep the bill's total honest, which mislabelled
    // the row the user then saw.
    val otherChargesSubunits: Long = 0,
    val detectedTotalSubunits: Long,
    // False when no tier produced a draft whose sum (computed server-side, never by the model) matched
    // the receipt's printed total — the draft shown is still the best available guess
    // (never a dead end), but the caller should flag it rather than treat it as a quiet success.
    // Defaults true for manual-entry / non-OCR construction paths, where "verification" doesn't apply.
    val verified: Boolean = true,
    // Header facts for the suggested bill name (see suggestBillTitle). Null when not printed or when the
    // server predates them.
    val merchantName: String? = null,
    val venueKind: VenueKind? = null,
    /** 24-hour "HH:MM" as printed on the receipt. */
    val printedTime: String? = null,
    /** "YYYY-MM-DD" as printed, unchecked. Run it through trustedReceiptDate before using it. */
    val printedDate: String? = null,
)

data class ReceiptDraftItem(
    val label: String,
    val quantity: Int,
    val lineTotalSubunits: Long,
)

/** One page of a receipt to OCR — a photo or a PDF. Several ride together as one multi-page bill. */
data class ReceiptOcrFile(
    val bytes: ByteArray,
    val mimeType: String,
)

/**
 * The outcome of a scan — a closed set the UI can render distinctly, so "you're offline", "we couldn't
 * read it", and "something went wrong" are three different messages instead of the same silent no-op.
 * The manual-entry path is always reachable from every non-[Success] state.
 */
sealed interface ScanOutcome {
    /** OCR produced an editable draft. [scanId] is the server's id for this scan, when it returns one
     *  (Plan A) — nullable so a client ahead of that deploy still works; attach as an analytics property
     *  only when present. */
    data class Success(val draft: ReceiptDraft, val scanId: String? = null) : ScanOutcome

    /** The extract ran but nothing usable came back (blurry, not a receipt, empty item list). */
    data object NoReceiptFound : ScanOutcome

    /** The device has no connection — we never attempted the upload. */
    data object Offline : ScanOutcome

    /** OCR isn't wired up (Supabase / the extract function isn't configured). */
    data object Unavailable : ScanOutcome

    /** A network or server error while extracting — a retry may succeed. [reason] is the analytics bucket:
     *  `timeout`, `network`, or `server_<status>`. A timeout usually means the server was still working. */
    data class Failed(val message: String? = null, val reason: String = "network") : ScanOutcome

    /** The server turned the request away without attempting the vision call — the per-user rate limit
     *  (429) today, any other explicit refusal later. Distinct from [Failed]: nothing went wrong, the
     *  caller just isn't allowed to spend another call right now. */
    data class Blocked(val reason: String) : ScanOutcome
}

/**
 * Turns a receipt photo (or several images / a PDF) into a structured draft (the `extract-receipt` edge
 * function → Claude vision). All [files] are read together as ONE bill, so a multi-page receipt yields a
 * single item list. The result is only ever a *first draft* the user edits before any money is computed.
 * The implementation pre-checks connectivity and never throws — every failure is a typed [ScanOutcome] so
 * the caller can guide the user (offline, couldn't-read, retryable error) instead of failing silently.
 */
interface ReceiptOcr {
    /** [groupId] rides along in the request so server-side analytics can attribute the scan to a group
     *  (Plan A); harmless if the server ignores it, and omitted from the body when null. */
    suspend fun extract(
        files: List<ReceiptOcrFile>,
        groupId: String? = null,
        onTransfer: (ReceiptTransfer) -> Unit = {},
    ): ScanOutcome

    /** A quick read of a receipt or transaction, with explicit failure outcomes. */
    suspend fun summarize(
        files: List<ReceiptOcrFile>,
        groupId: String?,
        onTransfer: (ReceiptTransfer) -> Unit = {},
    ): SummaryOutcome = SummaryOutcome.Unreadable

    /**
     * The quick read and the itemized read of the same pages. [onSummary] is called once, as soon as the quick
     * read is in, usually before the items. One upload where the transport supports it: sending the photo
     * twice was most of the wait on a phone's uplink.
     *
     * [onDraft] is called at most once, with items good enough to show while the full read finishes. They are
     * unconfirmed until this returns, and nothing should be saved from them before then.
     */
    suspend fun extractWithSummary(
        files: List<ReceiptOcrFile>,
        groupId: String?,
        onTransfer: (ReceiptTransfer) -> Unit = {},
        onDraft: (ScanOutcome.Success) -> Unit = {},
        onSummary: (SummaryOutcome) -> Unit,
    ): ScanOutcome =
        coroutineScope {
            launch { onSummary(summarize(files, groupId, onTransfer)) }
            extract(files, groupId)
        }
}

enum class ReceiptTransfer { Sending, Reading }

sealed interface SummaryOutcome {
    data class Read(val summary: ReceiptSummary) : SummaryOutcome
    data object Unreadable : SummaryOutcome
    data object NotReceipt : SummaryOutcome
    data object Offline : SummaryOutcome
    data object Cooldown : SummaryOutcome
}

/** Where a quick read's image came from. Only used to label the receipt row ("Card transaction"). */
enum class ReceiptSource { RECEIPT, CARD_TRANSACTION, INVOICE, PAYMENT_APP, OTHER }

/**
 * What one receipt or transaction screenshot says the expense was: the quick read behind "Split one
 * amount". Every field is optional; the editor fills only the fields the user has left empty.
 */
data class ReceiptSummary(
    val source: ReceiptSource,
    val merchantName: String?,
    val kind: VenueKind?,
    /** A built-in category key ("food"), as the model classified it. */
    val categoryKey: String?,
    /** 24-hour "HH:MM" as printed. */
    val printedTime: String?,
    /** "YYYY-MM-DD" as printed, unchecked. Run it through trustedReceiptDate before using it. */
    val printedDate: String? = null,
    /** 0 when no total could be read. */
    val totalSubunits: Long,
    val currency: String?,
    /** The model's own short name, used only where the title table has no wording for [kind]. */
    val shortTitle: String?,
)

/** The receipt row's caption for a read: "Restaurant receipt", "Card transaction", "Invoice". */
fun ReceiptSummary.sourceLabel(): String =
    when (source) {
        ReceiptSource.CARD_TRANSACTION -> "Card transaction"
        ReceiptSource.INVOICE -> "Invoice"
        ReceiptSource.PAYMENT_APP -> "Payment"
        ReceiptSource.RECEIPT, ReceiptSource.OTHER ->
            when (kind) {
                VenueKind.RESTAURANT -> "Restaurant receipt"
                VenueKind.CAFE -> "Cafe receipt"
                VenueKind.BAR -> "Bar receipt"
                VenueKind.GROCERY -> "Grocery receipt"
                VenueKind.SHOP -> "Store receipt"
                else -> "Receipt"
            }
    }

/** Venues whose receipt is a list of things different people ordered, so it is worth reading line by line. */
private val ItemizedVenues = setOf(VenueKind.RESTAURANT, VenueKind.BAR)

/**
 * True when a quick read looks like a bill people split by what each had: a printed restaurant or bar
 * receipt. A card or payment-app screenshot of the same place has no lines to split, so it stays one total.
 */
fun ReceiptSummary.looksItemized(): Boolean =
    (source == ReceiptSource.RECEIPT || source == ReceiptSource.OTHER) && kind in ItemizedVenues
