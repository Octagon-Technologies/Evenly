package app.splitevenly.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.data.people.CombineCoordinator
import app.splitevenly.data.people.CombineNotice
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.data.fx.DisplayCurrencyStore
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.people.CombinePlan
import app.splitevenly.domain.people.GroupLabel
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.domain.people.billsWithBoth
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.combineChoices
import app.splitevenly.domain.people.dismissPairs
import app.splitevenly.domain.people.key
import app.splitevenly.domain.people.peopleScopeOf
import app.splitevenly.domain.people.planCombine
import app.splitevenly.domain.people.planCombineWithMe
import app.splitevenly.domain.people.sameNameCards
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.repository.ProfileRepository
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.ui.components.EvToast
import app.splitevenly.ui.components.EvUndoToast
import app.splitevenly.ui.screen.people.CombineConfirmSheet
import app.splitevenly.ui.screen.people.CombineConfirmUi
import app.splitevenly.ui.screen.people.CombineScreen
import app.splitevenly.ui.screen.people.DisplayCurrencySheet
import app.splitevenly.ui.screen.people.RatesSheet
import app.splitevenly.ui.screen.people.ShownBalanceUi
import app.splitevenly.ui.screen.people.InGroupBalances
import app.splitevenly.ui.screen.people.KnownPersonUi
import app.splitevenly.ui.screen.people.PaymentsScreen
import app.splitevenly.ui.screen.people.PeopleListScreen
import app.splitevenly.ui.screen.people.PersonScreen
import app.splitevenly.ui.screen.people.knownPeopleFor
import app.splitevenly.ui.screen.people.personNets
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
internal fun rememberPeople(scope: PeopleScope = PeopleScope.All): PeopleSummary? {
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

private fun GroupLabel.paymentLabel(): String = if (isQuick) "One-time" else name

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

/** A People list's balances in its one currency, and whether the sheet that changes it is up. */
private class ListCurrency(
    val scope: PeopleScope,
    val balances: ShownBalances,
    val used: List<String>,
    private val picking: MutableState<Boolean>,
) {
    /** Null when every amount is already in the shown currency, so there is nothing to choose. */
    val onPick: (() -> Unit)? = { picking.value = true }.takeIf { balances.currency != null && used.any { it != balances.currency } }

    /** Goes after the screen it covers: emitted first, the sheet is painted underneath. */
    @Composable
    fun Sheet() {
        val store = koinInject<DisplayCurrencyStore>()
        val coroutines = rememberCoroutineScope()
        val current = balances.currency ?: return
        if (!picking.value) return
        DisplayCurrencySheet(
            usedLabel = "In your balances",
            current = current,
            used = used,
            onPick = { code -> coroutines.launch { store.set(listCurrencyKey(scope), code) } },
            onDismiss = { picking.value = false },
        )
    }
}

@Composable
private fun rememberListCurrency(
    summary: PeopleSummary?,
    scope: PeopleScope,
    labels: Map<String, GroupLabel>,
): ListCurrency {
    val open = remember(summary) { summary?.openPeople().orEmpty() }
    val picking = remember { mutableStateOf(false) }
    return ListCurrency(scope, rememberShownBalances(open, scope, labels), currenciesIn(open), picking)
}

/** Everyone with money open either way, once each. */
private fun PeopleSummary.openPeople(): List<Person> = (owing + youOwe).distinctBy { it.key }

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
        rememberViewerPayments(
            labels.keys.toList(),
            nameOf = { names[it.value] ?: "Someone" },
            inScope = { inScope(peopleScope, it, labels) },
        )
    val combine = koinInject<CombineCoordinator>()
    val cards = remember(summary, labels) { summary?.let { sameNameCards(it, labels) }.orEmpty() }
    // A second tap before the answered card leaves would settle the first one and take its Undo with it.
    var answering by remember(cards) { mutableStateOf<String?>(null) }
    val listed = rememberListCurrency(summary, peopleScope, labels)
    Box(Modifier.fillMaxSize()) {
        PeopleListScreen(
            summary = summary,
            shown = listed.balances.byPerson,
            currency = listed.balances.currency,
            onPickCurrency = listed.onPick,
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
                if (answering == card.key) return@PeopleListScreen
                answering = card.key
                val ids = card.members.map { it.personKey }
                scope.launch { combine.linkAll(me, ids.drop(1), ids.first(), capitalizeName(card.name)) }
            },
            onDismissCard = { card ->
                val me = auth.currentUserId.value ?: return@PeopleListScreen
                if (answering == card.key) return@PeopleListScreen
                answering = card.key
                scope.launch { combine.keepApart(me, dismissPairs(card)) }
            },
        )
        listed.Sheet()
    }
}

/** One person's page. [personKey] is [app.splitevenly.domain.people.Person.key]. */
@Composable
fun PersonRoute(
    personKey: String,
    onBack: () -> Unit,
    onCombine: () -> Unit,
    onOpenExpense: (PersonExpense) -> Unit,
    initialScope: String = "all",
    onSettle: (personKey: String, scope: String, currency: String) -> Unit = { _, _, _ -> },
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
    val combine = koinInject<CombineCoordinator>()
    var answering by remember(person) { mutableStateOf<String?>(null) }
    // Nothing is owed, so this is money paid ahead; frozen at open like the Settle sheet.
    var payingAhead by remember { mutableStateOf<Person?>(null) }
    val ids = person?.memberIds.orEmpty()
    val payments =
        rememberViewerPayments(
            person?.groupIds.orEmpty().toList(),
            nameOf = { person?.name ?: "Someone" },
            groupName = { labels[it]?.paymentLabel() },
            inScope = { inScope(peopleScope, it, labels) },
            withPeople = ids,
        )
    val store = koinInject<DisplayCurrencyStore>()
    val balance = person?.let { rememberShownBalances(summary?.openPeople().orEmpty(), peopleScope, labels, only = it).byPerson[it.key] }
    var picking by remember { mutableStateOf(false) }
    var showingRates by remember { mutableStateOf(false) }
    val moderation = rememberModeration()
    Box(Modifier.fillMaxSize()) {
        PersonScreen(
            person = person,
            onBack = onBack,
            onSettle = {
                person?.let { p ->
                    // Settle in the currency the page shows; the Settle screen converts the rest at today's rate.
                    val currency = balance?.target ?: personNets(p).firstOrNull()?.currency ?: return@let
                    onSettle(p.key, peopleScope.key(), currency)
                }
            },
            shown = balance?.let { ShownBalanceUi(it, onPickCurrency = { picking = true }, onShowRates = { showingRates = true }) },
            scopeOptions = options,
            scope = peopleScope,
            onSelectScope = { scopeKey = it.key() },
            onLinkMatch = { m ->
                val me = auth.currentUserId.value ?: return@PersonScreen
                val p = person?.takeIf { answering != m.userId } ?: return@PersonScreen
                answering = m.userId
                scope.launch { combine.linkAll(me, listOf(m.userId), p.key, capitalizeName(p.name)) }
            },
            onRuleOut = { m ->
                val me = auth.currentUserId.value ?: return@PersonScreen
                val p = person?.takeIf { answering != m.userId } ?: return@PersonScreen
                answering = m.userId
                scope.launch { combine.keepApart(me, listOf(m.userId to p.key)) }
            },
            onUnlink = { id ->
                val me = auth.currentUserId.value ?: return@PersonScreen
                scope.launch { people.unlink(me, id) }
            },
            onCombine = onCombine,
            onOpenExpense = onOpenExpense,
            onRecordPayment = person?.takeIf { it.extraHome != null }?.let { p -> { payingAhead = p } },
            payments = payments.list,
            previewPayment = payments.preview,
            onSavePayment = payments.save,
            onRemovePayment = payments.remove,
            onAddProof = payments.addProof,
            onRemoveProof = payments.removeProof,
            onReportProof = { p -> moderation.reportProof(p) { person?.name?.let(::capitalizeName) } },
        )
        if (picking && person != null && balance != null) {
            DisplayCurrencySheet(
                usedLabel = "Used with ${capitalizeName(person.name)}",
                current = balance.target,
                used = currenciesOf(person, labels),
                onPick = { code -> scope.launch { store.set(person.key, code) } },
                onDismiss = { picking = false },
            )
        }
        if (showingRates && person != null && balance != null) {
            RatesSheet(capitalizeName(person.name), balance, onDismiss = { showingRates = false })
        }
        payingAhead?.let { p ->
            val nothing = remember { NetPayment(emptyList()) }
            PersonPaymentSheet(
                person = p,
                currency = p.extraHome?.currency ?: "USD",
                ticked = nothing,
                all = nothing,
                viewerPays = true,
                onDismiss = { payingAhead = null },
                onSaved = { payingAhead = null },
            )
        }
        ModerationHost(moderation)
    }
}

/** Picks who else [personKey] is and confirms it. [onDone] leaves their page too: it may be about to change. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun CombineRoute(
    personKey: String,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val combine = koinInject<CombineCoordinator>()
    val scope = rememberCoroutineScope()
    val uid by auth.currentUserId.collectAsStateWithLifecycle()
    val summary = rememberPeople()
    val person = summary?.everyone?.firstOrNull { it.key == personKey || personKey in it.memberIds }
    val me = uid
    if (me == null || summary == null || person == null) {
        // Page-colored, never transparent: an empty Box shows the window through as black on iOS.
        Box(Modifier.fillMaxSize().background(EvenlyTheme.colors.page))
        return
    }
    val labels = rememberGroupLabels()
    val places = { p: Person ->
        p.groupIds
            .mapNotNull { labels[it]?.paymentLabel() }
            .distinct()
            .sorted()
            .joinToString(", ")
    }
    // (who was picked, what it writes); a null person is the viewer.
    var picked by remember { mutableStateOf<Pair<Person?, CombinePlan>?>(null) }
    var sent by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        CombineScreen(
            person = person,
            choices = remember(summary, person) { combineChoices(person, summary.everyone) },
            placesOf = places,
            onBack = onBack,
            onPick = { picked = it to planCombine(person, it) },
            onPickYou = { picked = null to planCombineWithMe(person, me.value) },
        )
        picked?.let { (other, plan) ->
            val preview by remember(plan) { people.observePeople(me, preview = plan) }.collectAsStateWithLifecycle(null)
            val bills by remember { people.observeBillPeople(me) }.collectAsStateWithLifecycle(emptyList())
            val combined = other?.let { preview?.everyone?.firstOrNull { p -> person.key in p.memberIds || it.key in p.memberIds } }
            CombineConfirmSheet(
                ui =
                    CombineConfirmUi(
                        person = person,
                        other = other,
                        combined = combined,
                        sharedGroups =
                            plan.pairs
                                .mapNotNull { labels[it.groupId] }
                                .map { if (it.isQuick) null else it.name }
                                .distinct(),
                        billsSplitAgain = remember(plan, bills) { billsWithBoth(plan, bills) },
                    ),
                placesOf = places,
                onCombine = {
                    if (!sent) {
                        sent = true
                        scope.launch {
                            combine.combine(me, plan, capitalizeName((combined ?: person).name), asMe = other == null)
                            onDone()
                        }
                    }
                },
                onDismiss = { picked = null },
            )
        }
    }
}

/**
 * The toast after combining two people or keeping them apart. Hosted over every screen, because confirming
 * leaves the one it happened on.
 */
@Composable
fun CombineToastHost(modifier: Modifier = Modifier) {
    val combine = koinInject<CombineCoordinator>()
    val scope = rememberCoroutineScope()
    val notice by combine.notice.collectAsStateWithLifecycle()
    val now = notice ?: return
    val text =
        when (now) {
            is CombineNotice.Combined -> "${now.name} is one person now"
            is CombineNotice.NowYou -> "${now.name} is now you"
            CombineNotice.KeptApart -> "Kept as different people"
            CombineNotice.Unreachable -> "Couldn't combine. Check your connection and try again."
            CombineNotice.Refused -> "Couldn't combine. One of them just changed, so try again."
        }
    val place = modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 100.dp)
    if (now.undoable) {
        EvUndoToast(text, onUndo = { scope.launch { combine.undo() } }, modifier = place)
    } else {
        EvToast(text, place, leadingIcon = null)
    }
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
    val labels = rememberGroupLabels()
    val listed = rememberListCurrency(summary, peopleScope, labels)
    Box(Modifier.fillMaxSize()) {
        PeopleListScreen(
            summary = summary,
            shown = listed.balances.byPerson,
            currency = listed.balances.currency,
            onPickCurrency = listed.onPick,
            userName = "",
            onOpenPerson = { onOpenPerson(it, peopleScope.key()) },
            onOpenSettings = {},
            paymentCount = payments.list.size,
            onOpenPayments = { onOpenPayments(peopleScope.key()) },
            inGroup = InGroupBalances(groupName, groupEmoji, onBack, onSeeAllGroups),
            topContent = topContent,
        )
        listed.Sheet()
    }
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
            groupName = { labels[it]?.paymentLabel() },
            inScope = { inScope(peopleScope, it, labels) },
            // On All groups each row says where it was; filtered, the bar already does.
            showGroup = peopleScope == PeopleScope.All,
        )
    val moderation = rememberModeration()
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
        onReportProof = { p -> moderation.reportProof(p) { names[it] } },
    )
    ModerationHost(moderation)
}
