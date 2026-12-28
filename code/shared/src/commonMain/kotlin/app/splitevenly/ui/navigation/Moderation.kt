package app.splitevenly.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.core.time.shortDate
import app.splitevenly.domain.activity.Receipt
import app.splitevenly.domain.expense.Expense
import app.splitevenly.domain.feedback.FeedbackOutcome
import app.splitevenly.domain.moderation.BlockedPerson
import app.splitevenly.domain.moderation.ReportKind
import app.splitevenly.domain.moderation.ReportReason
import app.splitevenly.domain.moderation.ReportSubmitter
import app.splitevenly.domain.moderation.ReportTarget
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.repository.ActivityRepository
import app.splitevenly.domain.repository.BlockRepository
import app.splitevenly.ui.components.EvUndoToast
import app.splitevenly.ui.screen.expense.BillModerationUi
import app.splitevenly.ui.screen.expense.photoCount
import app.splitevenly.ui.screen.moderation.BlockPersonSheet
import app.splitevenly.ui.screen.moderation.BlockedPeopleScreen
import app.splitevenly.ui.screen.moderation.BlockedPersonUi
import app.splitevenly.ui.screen.moderation.ReportScreen
import app.splitevenly.ui.screen.moderation.ReportSentSheet
import app.splitevenly.ui.screen.moderation.ReportSubjectUi
import app.splitevenly.ui.screen.moderation.firstNameOf
import app.splitevenly.ui.screen.settle.PaymentUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.koinInject

private const val BLOCKED_TOAST_MS = 6_000L

/** Someone who can be reported or blocked. [name] is null when this phone doesn't know them. */
data class ModeratedPerson(
    val userId: UserId,
    val name: String?,
)

/**
 * Report and block for one screen (docs/features/report-and-block.md): call [report] or [askToBlock] from it,
 * and render [ModerationHost] after it, last, so the form and sheets cover it.
 */
class Moderation internal constructor(
    private val blocks: BlockRepository,
    private val reports: ReportSubmitter?,
    private val scope: CoroutineScope,
) {
    internal data class OpenReport(
        val target: ReportTarget,
        val subject: ReportSubjectUi,
        val person: ModeratedPerson?,
    )

    internal data class Sent(
        val person: ModeratedPerson?,
        val queued: Boolean,
    )

    var blockedIds by mutableStateOf<Set<String>>(emptySet())
        internal set
    internal var form by mutableStateOf<OpenReport?>(null)
    internal var sending by mutableStateOf(false)
    internal var failure by mutableStateOf<FeedbackOutcome?>(null)
    internal var sent by mutableStateOf<Sent?>(null)
    internal var asking by mutableStateOf<ModeratedPerson?>(null)
    internal var justBlocked by mutableStateOf<ModeratedPerson?>(null)

    fun report(
        target: ReportTarget,
        title: String,
        person: ModeratedPerson?,
    ) {
        failure = null
        form = OpenReport(target, ReportSubjectUi(target.kind, title, person?.name), person)
    }

    fun askToBlock(person: ModeratedPerson) {
        asking = person
    }

    fun isBlocked(id: UserId): Boolean = id.value in blockedIds

    fun unblock(id: UserId) {
        if (justBlocked?.userId == id) justBlocked = null
        scope.launch { blocks.unblock(id) }
    }

    internal fun block(person: ModeratedPerson) {
        asking = null
        sent = null
        scope.launch { if (blocks.block(person.userId) is AppResult.Ok) justBlocked = person }
    }

    internal fun send(
        reason: ReportReason,
        note: String,
    ) {
        val open = form ?: return
        if (sending) return
        sending = true
        failure = null
        scope.launch {
            val outcome = reports?.report(open.target, reason, note) ?: FeedbackOutcome.Failed
            sending = false
            if (outcome == FeedbackOutcome.Sent || outcome == FeedbackOutcome.Queued) {
                form = null
                sent = Sent(open.person, queued = outcome == FeedbackOutcome.Queued)
            } else {
                failure = outcome
            }
        }
    }
}

@Composable
fun rememberModeration(): Moderation {
    val blocks = koinInject<BlockRepository>()
    val koin = getKoin()
    val scope = rememberCoroutineScope()
    val moderation = remember { Moderation(blocks, koin.getOrNull<ReportSubmitter>(), scope) }
    val blocked by remember { blocks.observeBlocked() }.collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(blocked) { moderation.blockedIds = blocked.mapTo(mutableSetOf()) { it.userId.value } }
    return moderation
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ModerationHost(
    m: Moderation,
    onEditBill: (() -> Unit)? = null,
    onLeaveGroup: (() -> Unit)? = null,
) {
    m.form?.let { open ->
        BackHandler { m.form = null }
        ReportScreen(
            subject = open.subject,
            onBack = { m.form = null },
            onSend = m::send,
            sending = m.sending,
            failure = m.failure,
            onEditBill =
                onEditBill?.let { edit ->
                    {
                        m.form = null
                        edit()
                    }
                },
        )
    }
    m.sent?.let { sent ->
        ReportSentSheet(
            personName = sent.person?.name,
            queued = sent.queued,
            onDone = { m.sent = null },
            onBlock =
                sent.person?.takeUnless { m.isBlocked(it.userId) }?.let { person ->
                    {
                        m.sent = null
                        m.askToBlock(person)
                    }
                },
        )
    }
    m.asking?.let { person ->
        BlockPersonSheet(
            personName = person.name,
            onBlock = { m.block(person) },
            onDismiss = { m.asking = null },
            onLeaveGroup =
                onLeaveGroup?.let { leave ->
                    {
                        m.asking = null
                        leave()
                    }
                },
        )
    }
    m.justBlocked?.let { person ->
        LaunchedEffect(person) {
            delay(BLOCKED_TOAST_MS)
            m.justBlocked = null
        }
        Box(Modifier.fillMaxSize().navigationBarsPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            EvUndoToast("${person.name?.let(::firstNameOf) ?: "This person"} is blocked", onUndo = { m.unblock(person.userId) })
        }
    }
}

/** Settings > Privacy > Blocked people, wired. */
@Composable
fun BlockedPeopleRoute(onBack: () -> Unit) {
    val blocks = koinInject<BlockRepository>()
    val scope = rememberCoroutineScope()
    val people by remember { blocks.observeBlocked() }.collectAsStateWithLifecycle(null as List<BlockedPerson>?)
    BlockedPeopleScreen(
        people = people?.map { BlockedPersonUi(it.userId.value, capitalizeName(it.displayName ?: "Someone"), shortDate(it.blockedAt)) },
        onUnblock = { id -> scope.launch { blocks.unblock(UserId(id)) } },
        onBack = onBack,
    )
}

/** A bill's report and block actions. Own bills and photos get none; a name with no account can't be blocked. */
@Composable
internal fun rememberBillModeration(
    moderation: Moderation,
    bill: Expense,
    receipts: List<Receipt>,
    me: UserId?,
    nameByUser: Map<String, String>,
): BillModerationUi {
    val activity = koinInject<ActivityRepository>()
    val hidden by remember(bill.id) { activity.observeHiddenReceiptCount(bill.id) }.collectAsStateWithLifecycle(0)
    val author = ModeratedPerson(bill.createdBy, nameByUser[bill.createdBy.value])
    val uploaders = receipts.map { it.uploadedBy }.distinct()
    return BillModerationUi(
        addedBy = if (me == null || bill.createdBy == me) null else author.name ?: "Someone",
        knowsAddedBy = author.name != null,
        blocked = moderation.isBlocked(bill.createdBy),
        photoNote =
            uploaders.singleOrNull()?.takeIf { it != me }?.let { by ->
                "${photoCount(receipts.size)} from ${nameByUser[by.value] ?: "someone who left"}"
            },
        hiddenPhotos = hidden,
        onReportBill = { moderation.report(ReportTarget(ReportKind.Bill, bill.id.value, bill.groupId), bill.title, author) },
        onBlock = { moderation.askToBlock(author) },
        onUnblock = { moderation.unblock(bill.createdBy) },
        onReportPhoto = { id ->
            receipts.firstOrNull { it.id.value == id }?.let { r ->
                moderation.report(
                    ReportTarget(ReportKind.Photo, id, bill.groupId),
                    "Photo on ${bill.title}",
                    ModeratedPerson(r.uploadedBy, nameByUser[r.uploadedBy.value]),
                )
            }
        },
        onReportProof = { p -> moderation.reportProof(p, bill.groupId) { nameByUser[it] } },
    )
}

/** Reports a payment's screenshot. The server finds its group from the photo, so [groupId] may be blank. */
internal fun Moderation.reportProof(
    p: PaymentUi,
    groupId: GroupId = GroupId(""),
    nameOf: (String) -> String?,
) {
    val photo = p.proofId ?: return
    report(
        ReportTarget(ReportKind.Photo, photo, groupId),
        "Payment screenshot",
        p.proofBy.takeIf { it.isNotBlank() }?.let { ModeratedPerson(UserId(it), nameOf(it)) },
    )
}
