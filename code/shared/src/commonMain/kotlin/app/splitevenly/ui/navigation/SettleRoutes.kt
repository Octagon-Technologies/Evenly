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
import app.splitevenly.core.time.todayUtc
import app.splitevenly.domain.fx.convertSide
import app.splitevenly.domain.repository.FxRepository
import app.splitevenly.ui.components.moneySubunits
import androidx.compose.runtime.produceState
import kotlin.time.ExperimentalTime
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
    val own = personNets(person).map { it.currency }
    // The person page's "Show in" currency comes in as [initialCurrency], so it is offered even when nothing
    // is owed in it: everything else is converted into it at today's rate (owner call, 2026-12-22, option A).
    val currencies = (own + listOfNotNull(initialCurrency)).distinct()
    var picked by rememberSaveable { mutableStateOf(initialCurrency) }
    val currency = picked?.takeIf { it in currencies } ?: currencies.firstOrNull() ?: "USD"
    val conversion = rememberSettleRates(person, currency)
    val rates = conversion.rates
    val lines =
        remember(person, currency, rates) {
            val open = (person.youOweExpenses + person.expenses).filter { it.currency == currency || it.currency in rates }
            // Each side of each currency converts as one figure, split across its lines, so the total is the
            // one the person page shows.
            val converted = HashMap<PersonExpense, Long>()
            open.filter { it.currency != currency }.groupBy { it.youOwe to it.currency }.forEach { (key, side) ->
                convertSide(side.map { it.amountSubunits }, rates.getValue(key.second)).forEachIndexed { i, v -> converted[side[i]] = v }
            }
            open.map { e ->
                val line = e.toNetLine().let { l -> converted[e]?.let { l.copy(amountSubunits = it) } ?: l }
                val meta = settleMeta(e, dayLabel(e.expenseDate, today), peopleScope)
                SettleLineUi(
                    line,
                    if (e.isExtra) paidExtraLabel(name, fromViewer = !e.youOwe) else e.title,
                    // The entered amount leads, so a narrow row cuts the group name rather than it.
                    if (e in converted) "${moneySubunits(e.amountSubunits, e.currency)} · $meta" else meta,
                )
            }
        }
    val anyConverted = (person.youOweExpenses + person.expenses).any { it.currency != currency && it.currency in rates }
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
                conversion = conversion.takeIf { anyConverted },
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
    /** Rates for the lines converted into [currency]; null when every line is already in it. */
    conversion: SettleRates? = null,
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
        if (conversion != null && plan.extraSubunits > 0L) {
            problem = "Part of this was converted from another currency, so pay up to ${moneySubunits(all.netSubunits, currency)}."
            return
        }
        saving = true
        problem = null
        scope.launch {
            try {
                val cash = oldestFirst(plan.paidSubunits, plan.net.targets)
                val legs = plan.net.legs(cash, plan.extraSubunits, person.extraHome?.groupId, viewerPays)
                when (val saved = people.recordPayment(viewer, person, currency, legs, app?.name, conversion?.rates.orEmpty(), conversion?.date)) {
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

/** Today's rates from a person's other currencies into [currency], and the day they are for. */
internal data class SettleRates(
    val rates: Map<String, Double>,
    val date: String,
)

@OptIn(ExperimentalTime::class)
@Composable
private fun rememberSettleRates(
    person: Person,
    currency: String,
): SettleRates {
    val fx = koinInject<FxRepository>()
    val others = (person.youOweExpenses + person.expenses).map { it.currency }.filter { it != currency }.toSet()
    val today = remember { Clock.System.todayUtc() }
    val rates by produceState(emptyMap<String, Double>(), others, currency) {
        value = if (others.isEmpty()) emptyMap() else fx.ratesTo(currency, others, today)
    }
    return SettleRates(rates, today)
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
