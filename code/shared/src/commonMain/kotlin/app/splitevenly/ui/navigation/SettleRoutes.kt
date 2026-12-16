package app.splitevenly.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.error.AppResult
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.time.localToday
import app.splitevenly.core.time.shortDate
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.oldestFirst
import app.splitevenly.domain.people.peopleScopeOf
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.domain.repository.PeopleRepository
import app.splitevenly.domain.settlement.CashPlan
import app.splitevenly.domain.settlement.NetLine
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.domain.settlement.buildDeepLink
import app.splitevenly.platform.UrlOpener
import app.splitevenly.ui.screen.group.dayLabel
import app.splitevenly.ui.screen.people.LastPaymentUi
import app.splitevenly.ui.screen.people.RecordPaymentSheet
import app.splitevenly.ui.screen.people.paidExtraLabel
import app.splitevenly.ui.screen.people.personNets
import app.splitevenly.ui.screen.settle.PeerPaymentHandle
import app.splitevenly.ui.screen.settle.SettleLineUi
import app.splitevenly.ui.screen.settle.SettlePersonScreen
import app.splitevenly.ui.screen.settle.appLabel
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Clock

/**
 * Settle with a person, wired. [scopeKey] is the filter their page had, so the amount asked for here is the
 * one that page showed (D-02). The ticked lines become a [NetPayment]; the payment sheet takes the cash and
 * every leg is written in one transaction.
 */
@Composable
fun SettlePersonRoute(
    personKey: String,
    scopeKey: String,
    initialCurrency: String?,
    onBack: () -> Unit,
    onSettled: () -> Unit,
) {
    val today = remember { Clock.System.localToday() }
    val peopleScope = peopleScopeOf(scopeKey)
    val summary = rememberPeople(peopleScope)
    val person = summary?.everyone?.firstOrNull { it.key == personKey || personKey in it.memberIds }
    if (person == null) {
        // Page-colored, never transparent: an empty Box shows the window through as black on iOS.
        Box(Modifier.fillMaxSize().background(EvenlyTheme.colors.page))
        return
    }
    val name = capitalizeName(person.name)
    val currencies = personNets(person).map { it.currency }
    var picked by rememberSaveable { mutableStateOf(initialCurrency) }
    val currency = picked?.takeIf { it in currencies } ?: currencies.firstOrNull() ?: "USD"
    val lines =
        remember(person, currency) {
            (person.youOweExpenses + person.expenses).filter { it.currency == currency }.map { e ->
                SettleLineUi(
                    e.toNetLine(),
                    if (e.isExtra) paidExtraLabel(name, fromViewer = !e.youOwe) else e.title,
                    settleMeta(e, dayLabel(e.expenseDate, today), peopleScope),
                )
            }
        }
    // What was on screen when the sheet opened: a sync landing behind it must not change what is being paid.
    var paying by remember { mutableStateOf<NetPayment?>(null) }

    Box(Modifier.fillMaxSize()) {
        SettlePersonScreen(
            peerName = name,
            currency = currency,
            lines = lines,
            onBack = onBack,
            onContinue = { paying = it },
            currencies = currencies.ifEmpty { listOf(currency) },
            onSelectCurrency = { picked = it },
        )
        paying?.let { ticked ->
            PersonPaymentSheet(
                person = person,
                currency = currency,
                ticked = ticked,
                all = remember { NetPayment(lines.map { it.line }) },
                viewerPays = ticked.viewerPays,
                onDismiss = { paying = null },
                onSaved = { onSettled() },
            )
        }
    }
}

/**
 * The payment sheet for a person, wired: payment apps, a screenshot, and writing every leg in one transaction.
 * With nothing owed, [ticked] is empty and the whole amount is paid ahead.
 */
@Composable
internal fun PersonPaymentSheet(
    person: Person,
    currency: String,
    ticked: NetPayment,
    all: NetPayment,
    viewerPays: Boolean,
    onDismiss: () -> Unit,
    onSaved: (paidSubunits: Long) -> Unit,
    showsTicks: Boolean = true,
) {
    val people = koinInject<PeopleRepository>()
    val auth = koinInject<AuthSession>()
    val urlOpener = koinInject<UrlOpener>()
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val me by auth.currentUserId.collectAsStateWithLifecycle()
    val handles = rememberPeerHandles(person, currency)
    val proofs = rememberPaymentProofs(GroupId(person.groupIds.firstOrNull().orEmpty()), me)
    val stagedProof = rememberStagedProof(proofs)
    // Frozen with the sheet, so the payment being saved can't turn into the one it repeats.
    val last = remember { person.lastPayment?.takeIf { it.currency == currency && (it.toUserId in person.memberIds) == viewerPays } }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun record(
        plan: CashPlan,
        app: PaymentApp?,
    ) {
        val viewer = me ?: return
        if (saving) return
        saving = true
        problem = null
        scope.launch {
            try {
                val cash = oldestFirst(plan.paidSubunits, plan.net.targets)
                val legs = plan.net.legs(cash, plan.extraSubunits, person.extraHome?.groupId, viewerPays)
                when (val saved = people.recordPayment(viewer, person, currency, legs, app?.name)) {
                    is AppResult.Ok -> {
                        // The screenshot belongs to the cash, so it goes on the payment that carried the most.
                        val cashIn =
                            legs.indices.filter { legs[it].viewerPays == viewerPays }.maxByOrNull {
                                (cash[legs[it].groupId] ?: 0L) + legs[it].extraSubunits
                            }
                        val record = cashIn?.let { saved.value[it] }
                        if (record != null) stagedProof.consume()?.let { proofs.attach(record.chainId, it, record.groupId) }
                        onSaved(plan.paidSubunits)
                    }

                    is AppResult.Err -> {
                        problem = "The payment was not saved because what's owed has changed. Close this and check the amounts."
                    }
                }
            } finally {
                saving = false
            }
        }
    }

    RecordPaymentSheet(
        personName = capitalizeName(person.name),
        currency = currency,
        viewerPays = viewerPays,
        ticked = ticked,
        all = all,
        showsTicks = showsTicks,
        onDismiss = { if (!saving) onDismiss() },
        onSave = ::record,
        lastPayment = last?.let { LastPaymentUi(it.amountSubunits, shortDate(it.settledAt)) },
        saving = saving,
        saveProblem = problem,
        handles = if (viewerPays) handles else emptyList(),
        onOpenApp = { h, amount ->
            val url = buildDeepLink(h.app, h.handle, amount, "Evenly", "balance").url
            if (url != null) urlOpener.open(url) else clipboard.setText(AnnotatedString(h.handle))
        },
        proofModel = stagedProof.model,
        onPickProof = { scope.launch { proofs.pick()?.let { stagedProof.replace(it, proofs) } } },
        onRemoveProof = { stagedProof.replace(null, proofs) },
    )
}

internal fun PersonExpense.toNetLine() = NetLine(groupId, expenseId, expenseDate, youOwe, amountSubunits, isExtra)

/** "Dec 10", plus where it was when the screen spans groups. */
private fun settleMeta(
    expense: PersonExpense,
    day: String,
    scope: PeopleScope,
): String {
    if (scope is PeopleScope.Group) return day
    return "$day · ${if (expense.isQuick) "One-time" else expense.groupName}"
}

/** The person's payment handles, their preferred one first. US apps, so only for dollars. */
@Composable
private fun rememberPeerHandles(
    person: Person,
    currency: String,
): List<PeerPaymentHandle> {
    val groups = koinInject<GroupRepository>()
    val groupId = (person.youOweGroups + person.groups).firstOrNull()?.groupId ?: person.extraHome?.groupId
    val members by remember(groupId) {
        groupId?.let { groups.observeMembers(GroupId(it)) } ?: flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    if (currency != "USD") return emptyList()
    val member = members.firstOrNull { it.userId.value in person.memberIds } ?: return emptyList()
    return PaymentApp.entries
        .mapNotNull { app -> member.paymentHandles[app]?.let { PeerPaymentHandle(app, app.appLabel, it) } }
        .sortedByDescending { it.app == member.preferredPaymentApp }
}
