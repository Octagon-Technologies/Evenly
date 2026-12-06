package app.splitevenly.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.people.GroupLabel
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.dismissPairs
import app.splitevenly.domain.people.key
import app.splitevenly.domain.people.linkPool
import app.splitevenly.domain.people.peopleScopeOf
import app.splitevenly.domain.people.sameNameCards
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.repository.ProfileRepository
import app.splitevenly.ui.screen.people.InGroupBalances
import app.splitevenly.ui.screen.people.KnownPersonUi
import app.splitevenly.ui.screen.people.LinkNamesScreen
import app.splitevenly.ui.screen.people.PaymentsScreen
import app.splitevenly.ui.screen.people.PeopleListScreen
import app.splitevenly.ui.screen.people.PersonScreen
import app.splitevenly.ui.screen.people.RecordPaymentSheet
import app.splitevenly.ui.screen.people.knownPeopleFor
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * The signed-in viewer's People summary for [scope], or null while there is no user or the first pull hasn't
 * landed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberPeople(scope: PeopleScope = PeopleScope.All): PeopleSummary? {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val hydration = koinInject<HydrationTracker>()
    val flow: Flow<PeopleSummary?> =
        remember(scope) {
            auth.currentUserId.flatMapLatest { uid ->
                if (uid == null) {
                    flowOf(null)
                } else {
                    combine(people.observePeople(uid, scope), hydration.observeUserReadiness(uid.value)) { summary, readiness ->
                        // Room answers empty before the first pull; only a landed pull may claim "nobody owes you".
                        val empty = summary.everyone.isEmpty()
                        if (empty && readiness != ListReadiness.Ready) null else summary
                    }
                }
            }
        }
    val summary by flow.collectAsStateWithLifecycle(null)
    return summary
}

/** The group filter's options for the signed-in viewer. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberScopeOptions(): List<ScopeOption> {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val flow = remember { auth.currentUserId.flatMapLatest { uid -> uid?.let { people.observeScopeOptions(it) } ?: flowOf(emptyList()) } }
    val options by flow.collectAsStateWithLifecycle(emptyList())
    return options.ifEmpty { listOf(ScopeOption(PeopleScope.All)) }
}

/** Every live group the viewer is in, by id, with its name and whether it is a one-time split. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberGroupLabels(): Map<String, GroupLabel> {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val flow = remember { auth.currentUserId.flatMapLatest { uid -> uid?.let { people.observeGroupLabels(it) } ?: flowOf(emptyMap()) } }
    val labels by flow.collectAsStateWithLifecycle(emptyMap())
    return labels
}

/** Whether a payment in [groupId] belongs to [scope]. */
private fun inScope(
    scope: PeopleScope,
    groupId: String,
    labels: Map<String, GroupLabel>,
): Boolean =
    when (scope) {
        PeopleScope.All -> true
        PeopleScope.OneTime -> labels[groupId]?.isQuick == true
        is PeopleScope.Group -> groupId == scope.groupId
    }

/** Every name the viewer knows each user id by, from People. */
private fun namesOf(summary: PeopleSummary?): Map<String, String> =
    summary
        ?.everyone
        .orEmpty()
        .flatMap { p -> p.memberIds.map { it to capitalizeName(p.name) } }
        .toMap()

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
    onOpenPerson: (personKey: String, scope: String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPayments: (scope: String) -> Unit = {},
) {
    val profiles = koinInject<ProfileRepository>()
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    val profile by profiles.observeProfile().collectAsStateWithLifecycle(null)
    var scopeKey by rememberSaveable { mutableStateOf("all") }
    val options = rememberScopeOptions()
    // A group that stops qualifying (paid off and quiet for a month) drops back to All rather than stranding the filter.
    val peopleScope = peopleScopeOf(scopeKey).takeIf { s -> options.any { it.scope == s } } ?: PeopleScope.All
    val summary = rememberPeople(peopleScope)
    val hydration = koinInject<HydrationTracker>()
    val uid by auth.currentUserId.collectAsStateWithLifecycle()
    val readiness by remember(uid) { uid?.let { hydration.observeUserReadiness(it.value) } ?: flowOf(ListReadiness.Waiting) }
        .collectAsStateWithLifecycle(ListReadiness.Waiting)
    val labels = rememberGroupLabels()
    val names = remember(summary) { namesOf(summary) }
    val payments =
        rememberViewerPayments(labels.keys.toList(), nameOf = { names[it.value] ?: "Someone" }, include = {
            inScope(peopleScope, it.groupId.value, labels)
        })
    // Cards answered on this screen leave at once, before the link rows round-trip through Room.
    val answered = remember { mutableStateListOf<String>() }
    val cards =
        remember(summary, labels, answered.toList()) {
            summary?.let { sameNameCards(it, labels) }.orEmpty().filter { it.key !in answered }
        }
    PeopleListScreen(
        summary = summary,
        userName = profile?.displayName?.takeIf { it.isNotBlank() && it != "You" } ?: "there",
        onOpenPerson = { onOpenPerson(it, peopleScope.key()) },
        onOpenSettings = onOpenSettings,
        sameNameCards = cards,
        scopeOptions = options,
        onSelectScope = { scopeKey = it.key() },
        paymentCount = payments.list.size,
        onOpenPayments = { onOpenPayments(peopleScope.key()) },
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
    initialScope: String = "all",
    // Filtered to one group, a payment goes through that group's settle screen, which knows the person's
    // payment app; across groups the split sheet below spreads it oldest first.
    onSettleInGroup: (groupId: String, peerUserId: String, currency: String, received: Boolean) -> Unit = { _, _, _, _ -> },
) {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val scope = rememberCoroutineScope()
    var scopeKey by rememberSaveable { mutableStateOf(initialScope) }
    val peopleScope = peopleScopeOf(scopeKey)
    val summary = rememberPeople(peopleScope)
    // A link can change which name is the key, so fall back to whichever person now holds the old one.
    val person = summary?.everyone?.firstOrNull { it.key == personKey || personKey in it.memberIds }
    val labels = rememberGroupLabels()
    // The filter on this page only offers groups this person shares with the viewer.
    val options =
        rememberScopeOptions().filter { o ->
            when (val s = o.scope) {
                PeopleScope.All -> true
                PeopleScope.OneTime -> person?.groupIds.orEmpty().any { labels[it]?.isQuick == true }
                is PeopleScope.Group -> s.groupId in person?.groupIds.orEmpty()
            }
        }
    // null: no sheet. false: they paid you. true: you paid them.
    var paying by remember { mutableStateOf<Boolean?>(null) }
    var paymentSaving by remember { mutableStateOf(false) }
    var paymentProblem by remember { mutableStateOf<String?>(null) }
    val ids = person?.memberIds.orEmpty()
    val payments =
        rememberViewerPayments(
            person?.groupIds.orEmpty().toList(),
            nameOf = { person?.name ?: "Someone" },
            include = { (it.fromUserId.value in ids || it.toUserId.value in ids) && inScope(peopleScope, it.groupId.value, labels) },
        )
    Box(Modifier.fillMaxSize()) {
        PersonScreen(
            person = person,
            onBack = onBack,
            onRecordPayment = {
                val g = person?.groups?.firstOrNull()
                if (peopleScope is PeopleScope.Group && g != null) {
                    onSettleInGroup(g.groupId, g.memberUserId, g.currency, true)
                } else {
                    paying = false
                }
            },
            onPay = {
                val g = person?.youOweGroups?.firstOrNull()
                if (peopleScope is PeopleScope.Group && g != null) {
                    onSettleInGroup(g.groupId, g.memberUserId, g.currency, false)
                } else {
                    paying = true
                }
            },
            scopeOptions = options,
            scope = peopleScope,
            onSelectScope = { scopeKey = it.key() },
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
        val viewerPays = paying
        if (viewerPays != null && person != null) {
            RecordPaymentSheet(
                person = person,
                saving = paymentSaving,
                saveProblem = paymentProblem,
                viewerPays = viewerPays,
                onDismiss = {
                    if (!paymentSaving) {
                        paying = null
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
                                if (people.recordPayment(me, person, currency, split, viewerPaid = viewerPays) is AppResult.Ok) {
                                    paying = null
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
    val person = summary?.everyone?.firstOrNull { it.key == personKey || personKey in it.memberIds }
    if (summary == null || person == null) {
        // Page-colored, never transparent: an empty Box shows the window through as black on iOS.
        Box(Modifier.fillMaxSize().background(EvenlyTheme.colors.page))
        return
    }
    val leftOut =
        (person.groups.map { it.groupName } + person.otherNames.map { it.groupName })
            .distinct()
    LinkNamesScreen(
        personName = capitalizeName(person.name),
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

/**
 * A group's Balances tab: People fixed to [groupId] (D3), so the numbers are the same ones People shows for
 * this group. [topContent] is the group's double-payment alert.
 */
@Composable
fun GroupPeopleRoute(
    groupId: String,
    groupName: String,
    groupEmoji: String,
    onBack: () -> Unit,
    onSeeAllGroups: () -> Unit,
    onOpenPerson: (personKey: String, scope: String) -> Unit,
    onOpenPayments: (scope: String) -> Unit,
    topContent: @Composable () -> Unit = {},
) {
    val peopleScope = remember(groupId) { PeopleScope.Group(groupId) }
    val summary = rememberPeople(peopleScope)
    val names = remember(summary) { namesOf(summary) }
    val payments = rememberViewerPayments(listOf(groupId), nameOf = { names[it.value] ?: "Someone" })
    PeopleListScreen(
        summary = summary,
        userName = "",
        onOpenPerson = { onOpenPerson(it, peopleScope.key()) },
        onOpenSettings = {},
        paymentCount = payments.list.size,
        onOpenPayments = { onOpenPayments(peopleScope.key()) },
        inGroup = InGroupBalances(groupName, groupEmoji, onBack, onSeeAllGroups),
        topContent = topContent,
    )
}

/** Every payment the viewer made or received, filtered like People (O7). */
@Composable
fun PaymentsRoute(
    initialScope: String,
    onBack: () -> Unit,
) {
    var scopeKey by rememberSaveable { mutableStateOf(initialScope) }
    val options = rememberScopeOptions()
    val peopleScope = peopleScopeOf(scopeKey)
    val labels = rememberGroupLabels()
    val summary = rememberPeople()
    val names = remember(summary) { namesOf(summary) }
    val payments =
        rememberViewerPayments(
            labels.keys.toList(),
            nameOf = { names[it.value] ?: "Someone" },
            include = { inScope(peopleScope, it.groupId.value, labels) },
            // On All groups each row says where it was; filtered, the bar already does.
            groupLabel =
                if (peopleScope == PeopleScope.All) {
                    { gid -> labels[gid]?.let { if (it.isQuick) "One-time" else it.name } }
                } else {
                    null
                },
        )
    PaymentsScreen(
        payments = payments.list,
        scopeOptions = options,
        scope = peopleScope,
        onSelectScope = { scopeKey = it.key() },
        onBack = onBack,
        previewPayment = payments.preview,
        onSavePayment = payments.save,
        onRemovePayment = payments.remove,
        onAddProof = payments.addProof,
        onRemoveProof = payments.removeProof,
    )
}
