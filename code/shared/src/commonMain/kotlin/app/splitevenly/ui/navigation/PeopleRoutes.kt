package app.splitevenly.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.dismissPairs
import app.splitevenly.domain.people.linkPool
import app.splitevenly.domain.people.sameNameCards
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.repository.ProfileRepository
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.ui.screen.people.KnownPersonUi
import app.splitevenly.ui.screen.people.LinkNamesScreen
import app.splitevenly.ui.screen.people.PeopleListScreen
import app.splitevenly.ui.screen.people.PersonScreen
import app.splitevenly.ui.screen.people.RecordPaymentSheet
import app.splitevenly.ui.screen.people.knownPeopleFor
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** The signed-in viewer's People summary, or null while there is no user or the first pull hasn't landed. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberPeople(): PeopleSummary? {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val hydration = koinInject<HydrationTracker>()
    val flow: Flow<PeopleSummary?> =
        remember {
            auth.currentUserId.flatMapLatest { uid ->
                if (uid == null) {
                    flowOf(null)
                } else {
                    combine(people.observePeople(uid), hydration.observeUserReadiness(uid.value)) { summary, readiness ->
                        // Room answers empty before the first pull; only a landed pull may claim "nobody owes you".
                        val empty = summary.owing.isEmpty() && summary.settled.isEmpty()
                        if (empty && readiness != ListReadiness.Ready) null else summary
                    }
                }
            }
        }
    val summary by flow.collectAsStateWithLifecycle(null)
    return summary
}

/** "People you know" for an add-by-name sheet in [groupId]: everyone from the viewer's other groups. */
@Composable
fun rememberKnownPeople(groupId: String): List<KnownPersonUi> {
    val summary = rememberPeople()
    return remember(summary, groupId) { summary?.let { knownPeopleFor(it.everyone, groupId) }.orEmpty() }
}

/** The People root tab. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun PeopleTabRoute(
    onOpenPerson: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val profiles = koinInject<ProfileRepository>()
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    val summary = rememberPeople()
    val hydration = koinInject<HydrationTracker>()
    val uid by auth.currentUserId.collectAsStateWithLifecycle()
    val readiness by remember(uid) { uid?.let { hydration.observeUserReadiness(it.value) } ?: flowOf(ListReadiness.Waiting) }
        .collectAsStateWithLifecycle(ListReadiness.Waiting)
    val labelsFlow =
        remember {
            auth.currentUserId.flatMapLatest { uid -> uid?.let { people.observeGroupLabels(it) } ?: flowOf(emptyMap()) }
        }
    val labels by labelsFlow.collectAsStateWithLifecycle(emptyMap())
    // Cards answered on this screen leave at once, before the link rows round-trip through Room.
    val answered = remember { mutableStateListOf<String>() }
    val cards =
        remember(summary, labels, answered.toList()) {
            summary?.let { sameNameCards(it, labels) }.orEmpty().filter { it.key !in answered }
        }
    PeopleListScreen(
        summary = summary,
        userName = profile?.displayName?.takeIf { it.isNotBlank() && it != "You" } ?: "there",
        onOpenPerson = onOpenPerson,
        onOpenSettings = onOpenSettings,
        sameNameCards = cards,
        loadFailure = readiness as? ListReadiness.Failed,
        onRetry = { uid?.let { scope.launch { hydration.retry(it.value) } } },
        onLinkCard = { card ->
            val me = auth.currentUserId.value ?: return@PeopleListScreen
            answered += card.key
            val anchor = card.members.first().personKey
            scope.launch { people.link(me, card.members.drop(1).map { it.personKey }, anchor) }
        },
        onDismissCard = { card ->
            val me = auth.currentUserId.value ?: return@PeopleListScreen
            answered += card.key
            scope.launch { dismissPairs(card).forEach { (userId, personKey) -> people.ruleOut(me, listOf(userId), personKey) } }
        },
    )
}

/** One person's page. [personKey] is [app.splitevenly.domain.people.Person.key]. */
@Composable
fun PersonRoute(
    personKey: String,
    onBack: () -> Unit,
    onLinkOtherNames: () -> Unit,
    onOpenExpense: (PersonExpense) -> Unit,
) {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    val summary = rememberPeople()
    // A link can change which name is the key, so fall back to whichever person now holds the old one.
    val person = summary?.let { s -> (s.owing + s.settled).firstOrNull { it.key == personKey || personKey in it.memberIds } }
    var paying by remember { mutableStateOf(false) }
    var paymentSaving by remember { mutableStateOf(false) }
    var paymentProblem by remember { mutableStateOf<String?>(null) }
    val payments = rememberPersonPayments(person)
    Box(Modifier.fillMaxSize()) {
        PersonScreen(
            person = person,
            onBack = onBack,
            onRecordPayment = { paying = true },
            onLinkMatch = { m ->
                val me = auth.currentUserId.value ?: return@PersonScreen
                person?.let { p -> scope.launch { people.link(me, listOf(m.userId), p.key) } }
            },
            onRuleOut = { m ->
                val me = auth.currentUserId.value ?: return@PersonScreen
                person?.let { p -> scope.launch { people.ruleOut(me, listOf(m.userId), p.key) } }
            },
            onUnlink = { id ->
                val me = auth.currentUserId.value ?: return@PersonScreen
                scope.launch { people.unlink(me, id) }
            },
            onLinkOtherNames = onLinkOtherNames,
            onOpenExpense = onOpenExpense,
            payments = payments.list,
            previewPayment = payments.preview,
            onSavePayment = payments.save,
            onRemovePayment = payments.remove,
            onAddProof = payments.addProof,
            onRemoveProof = payments.removeProof,
        )
        if (paying && person != null) {
            RecordPaymentSheet(
                person = person,
                saving = paymentSaving,
                saveProblem = paymentProblem,
                onDismiss = {
                    if (!paymentSaving) {
                        paying = false
                        paymentProblem = null
                    }
                },
                onSave = { currency, split ->
                    val me = auth.currentUserId.value ?: return@RecordPaymentSheet
                    if (!paymentSaving) {
                        paymentSaving = true
                        paymentProblem = null
                        scope.launch {
                            try {
                                if (people.recordPayment(me, person, currency, split) is AppResult.Ok) {
                                    paying = false
                                } else {
                                    paymentProblem = "The payment was not recorded. Check the current group balances and try again."
                                }
                            } finally {
                                paymentSaving = false
                            }
                        }
                    }
                },
            )
        }
    }
}

/** "Link other names" for one person. */
@Composable
fun LinkNamesRoute(
    personKey: String,
    onBack: () -> Unit,
) {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    val summary = rememberPeople()
    val person = summary?.let { s -> (s.owing + s.settled).firstOrNull { it.key == personKey || personKey in it.memberIds } }
    if (summary == null || person == null) {
        // Page-colored, never transparent: an empty Box shows the window through as black on iOS.
        Box(Modifier.fillMaxSize().background(EvenlyTheme.colors.page))
        return
    }
    val leftOut =
        (person.groups.map { it.groupName } + person.otherNames.map { it.groupName })
            .distinct()
    LinkNamesScreen(
        personName = person.name,
        leftOut = leftOut,
        candidates = linkPool(person, summary),
        onBack = onBack,
        onSave = { ids ->
            val me = auth.currentUserId.value ?: return@LinkNamesScreen
            scope.launch {
                people.link(me, ids, person.key)
                onBack()
            }
        },
    )
}

/** The person page's payments list and the actions behind it, every one routed to the payment's own group. */
private class PersonPayments(
    val list: List<PaymentUi>,
    val preview: suspend (PaymentUi, Long) -> PaymentPreviewUi,
    val save: suspend (PaymentUi, Long) -> String?,
    val remove: (PaymentUi) -> Unit,
    val addProof: (PaymentUi) -> Unit,
    val removeProof: (PaymentUi) -> Unit,
)

/**
 * Every live payment between the viewer and [person] (any of their linked names) across the groups they
 * share, newest first. Gap #4 of the Nov 2026 round: a payment recorded on this page must be editable on
 * it, so each row gets the same action sheet and edit sheet as the settle screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberPersonPayments(person: Person?): PersonPayments {
    val settlements = koinInject<SettlementRepository>()
    val auth = koinInject<AuthSession>()
    val me by auth.currentUserId.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val groupIds = person?.groupIds.orEmpty().sorted()
    val records by remember(groupIds) {
        if (groupIds.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(groupIds.map { settlements.observeSettlements(GroupId(it)) }) { lists -> lists.flatMap { it.toList() } }
        }
    }.collectAsStateWithLifecycle(emptyList())
    val covered: Map<SettlementId, List<String>> by remember(groupIds) {
        if (groupIds.isEmpty()) {
            flowOf(emptyMap())
        } else {
            combine(groupIds.map { settlements.observeCoveredExpenseTitles(GroupId(it)) }) { maps ->
                maps.fold(emptyMap<SettlementId, List<String>>()) { acc, m -> acc + m }
            }
        }
    }.collectAsStateWithLifecycle(emptyMap())
    // A screenshot hangs off its group's proofs, so keep one per group the person shares with the viewer.
    val proofsByGroup = groupIds.associateWith { gid -> key(gid) { rememberPaymentProofs(GroupId(gid), me) } }
    val ids = person?.memberIds.orEmpty()
    val viewer = me
    val mine =
        records
            .filter { (it.fromUserId == viewer && it.toUserId.value in ids) || (it.fromUserId.value in ids && it.toUserId == viewer) }
            .sortedByDescending { it.settledAt }
    val groupOf = mine.associate { it.id.value to it.groupId.value }
    val currencyOf = mine.associate { it.id.value to it.paymentCurrency }
    val list =
        mine.map { s ->
            val ui =
                paymentUi(s, viewer, s.paymentAmountSubunits, covered[s.id]?.size ?: 1) { id ->
                    if (id == viewer) "You" else person?.name ?: "Someone"
                }.copy(currency = s.paymentCurrency)
            proofsByGroup[s.groupId.value]?.decorate(ui) ?: ui
        }
    return PersonPayments(
        list = list,
        preview = { p, amount -> paymentPreview(settlements, p.id, amount, currencyOf[p.id] ?: p.currency, scopeExpenseId = null) },
        save = { p, amount -> savePaymentEdit(settlements, p.id, amount, viewer, scopeExpenseId = null) },
        remove = { p -> scope.launch { settlements.voidSettlement(SettlementId(p.id), viewer) } },
        addProof = { p -> proofsByGroup[groupOf[p.id]]?.let { proofs -> scope.launch { proofs.pickAndAttach(p.chainId) } } },
        removeProof = { p ->
            val proofs = proofsByGroup[groupOf[p.id]]
            val proofId = p.proofId
            if (proofs != null && proofId != null) scope.launch { proofs.remove(proofId) }
        },
    )
}
