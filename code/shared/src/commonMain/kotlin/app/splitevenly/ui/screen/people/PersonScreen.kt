package app.splitevenly.ui.screen.people

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.LinkCandidate
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.settle.PaymentEditOverlays
import app.splitevenly.ui.screen.settle.PAYMENTS_COLLAPSED
import app.splitevenly.ui.screen.settle.PaymentListSection
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.screen.settle.rememberPaymentEditState
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * One person's page (`design/brainstorm/people-netted-final.html`): the amount between you, the two sides it
 * comes from, Settle up, then the expenses behind it. Someone with nothing owed opens on their history
 * instead: paid expenses and the payments that cleared them on one timeline. Tapping an expense opens it
 * where editing already lives. [person] null renders the bare page while the data loads.
 */
@Composable
fun PersonScreen(
    person: Person?,
    onBack: () -> Unit,
    onSettle: () -> Unit,
    onLinkMatch: (LinkCandidate) -> Unit,
    onRuleOut: (LinkCandidate) -> Unit,
    onUnlink: (String) -> Unit,
    onLinkOtherNames: () -> Unit,
    onOpenExpense: (PersonExpense) -> Unit,
    onRecordPayment: (() -> Unit)? = null,
    // Payments between you and this person in any group, newest first.
    payments: List<PaymentUi> = emptyList(),
    previewPayment: suspend (PaymentUi, Long) -> PaymentPreviewUi = { _, _ -> PaymentPreviewUi() },
    onSavePayment: suspend (PaymentUi, Long) -> String? = { _, _ -> null },
    onRemovePayment: (PaymentUi) -> Unit = {},
    onAddProof: (PaymentUi) -> Unit = {},
    onRemoveProof: (PaymentUi) -> Unit = {},
    // The group filter, limited to groups this person shares with you; empty hides the bar.
    scopeOptions: List<ScopeOption> = emptyList(),
    scope: PeopleScope = PeopleScope.All,
    onSelectScope: (PeopleScope) -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val paymentSheets = rememberPaymentEditState()
    var paidOpen by rememberSaveable { mutableStateOf(false) }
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
            val open = (person.expenses + person.youOweExpenses).filterNot { it.isExtra }
            // With only extra money open there is no expense to list, so the history explains it instead.
            val owed = (person.owesYou || person.youOweThem) && open.isNotEmpty()
            val timeline =
                if (owed) personTimeline(open) else personTimeline(open + person.paidExpenses, payments)
            val showGroup = scope !is PeopleScope.Group
            // A same-name match is a question about this person's total, so it outranks the list; linked names are not.
            val namesFirst = person.sameNameMatches.isNotEmpty()

            fun LazyListScope.names() {
                if (scope == PeopleScope.All) {
                    item(key = "names") { NamesCard(person, onLinkMatch, onRuleOut, onUnlink, onLinkOtherNames) }
                }
            }

            fun LazyListScope.rows(
                months: Map<String, List<TimelineRow>>,
                prefix: String,
            ) {
                months.forEach { (month, rows) ->
                    item(key = "$prefix-m-$month") {
                        Text(
                            month.uppercase(),
                            style = t.sectionLabel.copy(color = c.ink3),
                            modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                        )
                    }
                    items(rows, key = { prefix + it.key }) { row ->
                        when (row) {
                            is TimelineRow.Expense -> {
                                TimelineExpenseRow(row.expense, name, showGroup) { onOpenExpense(row.expense) }
                            }

                            is TimelineRow.Payment -> {
                                TimelinePaymentRow(row.payment) { paymentSheets.action = row.payment.whole ?: row.payment }
                            }
                        }
                    }
                }
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "hero") { PersonHero(person, inScope, onSettle, onRecordPayment) }
                if (namesFirst) names()
                rows(timeline, "t")
                if (owed && payments.isNotEmpty()) {
                    item(key = "payments") {
                        Box(Modifier.padding(top = 8.dp)) {
                            PaymentListSection(
                                payments,
                                currencyCode = payments.first().currency,
                                onOpen = { paymentSheets.action = it },
                                onOpenProof = { paymentSheets.viewingProof = it },
                                collapsedCount = PAYMENTS_COLLAPSED,
                            )
                        }
                    }
                }
                if (owed && person.paidExpenses.isNotEmpty()) {
                    item(key = "paid-toggle") {
                        SectionToggle("Paid expenses · ${person.paidExpenses.size}", paidOpen) { paidOpen = !paidOpen }
                    }
                    if (paidOpen) rows(personTimeline(person.paidExpenses), "p")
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
        )
    }
}

@Composable
private fun NamesCard(
    person: Person,
    onLinkMatch: (LinkCandidate) -> Unit,
    onRuleOut: (LinkCandidate) -> Unit,
    onUnlink: (String) -> Unit,
    onLinkOtherNames: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val matches = person.sameNameMatches
    // Nothing to review and nothing linked: the button alone, not a card that opens onto one button.
    if (matches.isEmpty() && person.otherNames.isEmpty()) {
        LinkOtherNamesButton(onLinkOtherNames)
        return
    }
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
            LinkOtherNamesButton(onLinkOtherNames)
        }
    }
}

@Composable
private fun LinkOtherNamesButton(onClick: () -> Unit) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .border(1.dp, c.borderStrong, shape)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("+ Link other names", style = t.buttonSmall.copy(color = c.blueText))
    }
}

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
