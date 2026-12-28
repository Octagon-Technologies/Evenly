package app.splitevenly.ui.screen.people

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.LinkCandidate
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.fx.convertSubunits
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSegmented
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.settle.PaymentEditOverlays
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.screen.settle.rememberPaymentEditState
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * One person's page (`design/brainstorm/person-history-final.html`): the amount between you, then two tabs.
 * Expenses lists what is still owed above what is paid back; Payments lists the payments on their own, so a
 * payment never sits in a list of bills looking like one. Tapping an expense opens it where editing already
 * lives. [person] null renders the bare page while the data loads.
 */
@Composable
fun PersonScreen(
    person: Person?,
    onBack: () -> Unit,
    onSettle: () -> Unit,
    onLinkMatch: (LinkCandidate) -> Unit,
    onRuleOut: (LinkCandidate) -> Unit,
    onUnlink: (String) -> Unit,
    onCombine: () -> Unit,
    onOpenExpense: (PersonExpense) -> Unit,
    onRecordPayment: (() -> Unit)? = null,
    // Payments between you and this person in any group, newest first.
    payments: List<PaymentUi> = emptyList(),
    previewPayment: suspend (PaymentUi, Long) -> PaymentPreviewUi = { _, _ -> PaymentPreviewUi() },
    onSavePayment: suspend (PaymentUi, Long) -> String? = { _, _ -> null },
    onRemovePayment: (PaymentUi) -> Unit = {},
    onAddProof: (PaymentUi) -> Unit = {},
    onRemoveProof: (PaymentUi) -> Unit = {},
    onReportProof: ((PaymentUi) -> Unit)? = null,
    // The group filter, limited to groups this person shares with you; empty hides the bar.
    scopeOptions: List<ScopeOption> = emptyList(),
    scope: PeopleScope = PeopleScope.All,
    onSelectScope: (PeopleScope) -> Unit = {},
    /** The balance in the currency picked for this person; null keeps every amount in its own currency. */
    shown: ShownBalanceUi? = null,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val paymentSheets = rememberPaymentEditState()
    var tab by rememberSaveable(person?.key) { mutableStateOf(PersonTab.Expenses) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page)) {
            StatusBarScrim(c.page)
            EvTopBar(
                title = person?.name?.let(::capitalizeName) ?: "",
                navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) },
                showDivider = false,
            )
            if (person == null) return@Column
            if (scopeOptions.size > 1) {
                PeopleScopeBar(scopeOptions, scope, onSelectScope, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp))
            }
            val scopeName = scopeOptions.firstOrNull { it.scope == scope }?.let(::scopeLabel)
            val inScope = if (scope == PeopleScope.All || scopeName == null) "" else " in $scopeName"
            val name = capitalizeName(person.name)
            val open = (person.expenses + person.youOweExpenses).filterNot { it.isExtra }.sortedWith(NEWEST_FIRST)
            val paid = person.paidExpenses.sortedWith(NEWEST_FIRST)
            val bothWays = open.any { it.youOwe } && open.any { !it.youOwe }
            val showGroup = scope !is PeopleScope.Group
            // A same-name match is a question about this person's total, so it outranks the list; linked names are not.
            val namesFirst = person.sameNameMatches.isNotEmpty() && scope == PeopleScope.All

            fun LazyListScope.names() {
                // Linked names are about the whole person, so a filtered page leaves them out.
                if (scope != PeopleScope.All || (person.sameNameMatches.isEmpty() && person.otherNames.isEmpty())) return
                item(key = "names") { NamesCard(person, onLinkMatch, onRuleOut, onUnlink) }
            }

            // An open expense in the shown currency, for the "≈" under a foreign row and a section's total.
            fun shownAmount(e: PersonExpense): Long? {
                val b = shown?.balance ?: return null
                if (e.currency == b.target) return e.amountSubunits
                val rate = b.converted.firstOrNull { it.currency == e.currency }?.rate ?: return null
                return convertSubunits(e.amountSubunits, rate)
            }

            fun sectionTotal(list: List<PersonExpense>): PersonExpense? {
                val own = stillOwedTotal(list)
                val b = shown?.balance ?: return own
                if (own != null && own.currency == b.target) return own
                val first = list.firstOrNull() ?: return null
                if (list.any { it.youOwe != first.youOwe }) return own
                // The whole side reads the card's own figure: converting it afresh can round a subunit away from it.
                val side = if (first.youOwe) person.youOweExpenses else person.expenses
                val convertible = list.all { it.currency == b.target || b.converted.any { p -> p.currency == it.currency } }
                if (convertible && list.size == side.size && b.unconverted.isEmpty()) {
                    return first.copy(amountSubunits = if (first.youOwe) b.youOweSubunits else b.theyOweSubunits, currency = b.target)
                }
                // Otherwise sum each currency, then convert once.
                val total =
                    list.groupBy { it.currency }.entries.sumOf { (cur, rows) ->
                        val sum = rows.sumOf { it.amountSubunits }
                        if (cur == b.target) {
                            sum
                        } else {
                            convertSubunits(sum, b.converted.firstOrNull { it.currency == cur }?.rate ?: return own)
                        }
                    }
                return first.copy(amountSubunits = total, currency = b.target)
            }

            fun LazyListScope.heading(
                key: String,
                label: String,
                total: PersonExpense? = null,
                first: Boolean = false,
            ) {
                item(key = key) {
                    // A later section gets more room above it, so its heading doesn't read as the card above's footer.
                    Row(
                        Modifier.fillMaxWidth().padding(top = if (first) 10.dp else 24.dp, start = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, style = t.rowTitle, modifier = Modifier.weight(1f))
                        total?.let { TotalChip(it) }
                    }
                }
            }

            fun LazyListScope.emptyNote(text: String) {
                item(key = "empty") {
                    Text(
                        text,
                        style = t.body.copy(color = c.ink3),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                    )
                }
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "hero") { PersonHero(person, inScope, onSettle, onRecordPayment, onCombine, shown) }
                if (namesFirst) names()
                item(key = "tabs") {
                    // On top of the list's 8dp: the hero ends in an outlined button that otherwise reads as part of the tabs.
                    Box(Modifier.padding(top = 8.dp)) {
                        EvSegmented(PersonTab.entries.map { it.label }, tab.label, { l -> tab = PersonTab.entries.first { it.label == l } })
                    }
                }
                when (tab) {
                    PersonTab.Expenses -> {
                        // Both ways at once: one section per direction, so no row has to say which way it runs.
                        val sections =
                            if (bothWays) {
                                open.partition { !it.youOwe }.toList().zip(listOf(false, true)).map { (list, youOwe) ->
                                    owesLabel(name, youOwe) to list
                                }
                            } else {
                                listOf("Still owed" to open)
                            }
                        sections.filter { it.second.isNotEmpty() }.forEachIndexed { i, (label, list) ->
                            heading("owed-h$i", label, sectionTotal(list), first = i == 0)
                            item(key = "owed$i") {
                                ExpenseListCard(list) { e ->
                                    val approx = shown?.balance?.target?.takeIf { it != e.currency }?.let { target ->
                                        shownAmount(e)?.let { "≈ " + moneySubunits(it, target) }
                                    }
                                    OpenExpenseRow(e, showGroup, approx) { onOpenExpense(e) }
                                }
                            }
                        }
                        if (paid.isNotEmpty()) {
                            heading("paid-h", "Paid back", first = open.isEmpty())
                            item(key = "paid") {
                                ExpenseListCard(paid) { e -> PaidExpenseRow(e, showGroup) { onOpenExpense(e) } }
                            }
                        }
                        if (open.isEmpty() && paid.isEmpty()) emptyNote("No expenses with $name yet")
                    }

                    PersonTab.Payments -> {
                        if (payments.isEmpty()) emptyNote("No payments with $name yet")
                        personTimeline(emptyList(), payments).forEach { (month, rows) ->
                            item(key = "m-$month") {
                                Text(
                                    month.uppercase(),
                                    style = t.sectionLabel,
                                    modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                                )
                            }
                            items(rows.filterIsInstance<TimelineRow.Payment>(), key = { it.key }) { row ->
                                TimelinePaymentRow(row.payment) { paymentSheets.action = row.payment.whole ?: row.payment }
                            }
                        }
                    }
                }
                if (!namesFirst) names()
            }
        }
        PaymentEditOverlays(
            state = paymentSheets,
            currencyCode = payments.firstOrNull()?.currency ?: "USD",
            preview = previewPayment,
            onSave = onSavePayment,
            onRemove = onRemovePayment,
            onAddProof = onAddProof,
            onRemoveProof = onRemoveProof,
            onReportProof = onReportProof,
        )
    }
}

@Composable
private fun NamesCard(
    person: Person,
    onLinkMatch: (LinkCandidate) -> Unit,
    onRuleOut: (LinkCandidate) -> Unit,
    onUnlink: (String) -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val matches = person.sameNameMatches
    var open by rememberSaveable(person.key) { mutableStateOf(matches.isNotEmpty()) }
    val label =
        when {
            matches.isNotEmpty() -> "Same name elsewhere · ${matches.size}"
            else -> "Other names · ${person.otherNames.size}"
        }
    EvCard(padded = true, modifier = Modifier.animateContentSize()) {
        SectionToggle(label, open) { open = !open }
        if (!open) return@EvCard
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            matches.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "\"${capitalizeName(m.name)}\" in ${m.groupEmoji} ${m.groupName}",
                            style = t.body,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text("Owes you ${totalsText(m.owedByCurrency)}", style = t.caption.copy(color = c.ink3))
                    }
                    EvButton(
                        onClick = { onLinkMatch(m) },
                        small = true,
                        fillMaxWidth = false,
                        variant = ButtonVariant.Primary,
                    ) { Text("Link") }
                    Spacer(Modifier.width(4.dp))
                    EvButton(onClick = { onRuleOut(m) }, small = true, fillMaxWidth = false, variant = ButtonVariant.Text) { Text("No") }
                }
            }
            person.otherNames.forEach { n ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "\"${capitalizeName(n.name)}\" in ${n.groupEmoji} ${n.groupName}",
                        style = t.body,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                    )
                    EvButton(
                        onClick = { onUnlink(n.userId) },
                        small = true,
                        fillMaxWidth = false,
                        variant = ButtonVariant.Text,
                    ) { Text("Unlink") }
                }
            }
        }
    }
}

/** Tabs are screen state, not routes, so Back leaves the page instead of cycling them. */
private enum class PersonTab(
    val label: String,
) {
    Expenses("Expenses"),
    Payments("Payments"),
}

private val NEWEST_FIRST = compareByDescending<PersonExpense> { it.expenseDate }.thenBy { it.expenseId }

private val MONTHS =
    listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

/** "November 2026" from an ISO day; the raw text if it doesn't parse. */
internal fun monthLabel(iso: String): String {
    val name = monthName(iso) ?: return iso
    return "$name ${iso.take(4)}"
}

internal fun monthShort(iso: String): String = monthName(iso)?.take(3) ?: ""

private fun monthName(iso: String): String? =
    if (iso.length <
        7
    ) {
        null
    } else {
        iso.substring(5, 7).toIntOrNull()?.let { MONTHS.getOrNull(it - 1) }
    }
