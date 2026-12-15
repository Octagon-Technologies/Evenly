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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.LinkCandidate
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExpense
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.screen.settle.PaymentEditOverlays
import app.splitevenly.ui.screen.settle.PAYMENTS_COLLAPSED
import app.splitevenly.ui.screen.settle.PaymentListSection
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.screen.settle.rememberPaymentEditState
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * One person's page: what they owe you and what you owe them (two cards, never netted), a collapsible names card (same-name matches to Link or rule out,
 * names already linked, and "Link other names"), and a timeline of the expenses behind the total. Read
 * only: tapping an expense opens it where editing already lives. [person] null renders the bare page
 * while the data loads.
 */
@Composable
fun PersonScreen(
    person: Person?,
    onBack: () -> Unit,
    onRecordPayment: () -> Unit,
    onLinkMatch: (LinkCandidate) -> Unit,
    onRuleOut: (LinkCandidate) -> Unit,
    onUnlink: (String) -> Unit,
    onLinkOtherNames: () -> Unit,
    onOpenExpense: (PersonExpense) -> Unit,
    // Payments between you and this person in any group, newest first.
    payments: List<PaymentUi> = emptyList(),
    previewPayment: suspend (PaymentUi, Long) -> PaymentPreviewUi = { _, _ -> PaymentPreviewUi() },
    onSavePayment: suspend (PaymentUi, Long) -> String? = { _, _ -> null },
    onRemovePayment: (PaymentUi) -> Unit = {},
    onAddProof: (PaymentUi) -> Unit = {},
    onRemoveProof: (PaymentUi) -> Unit = {},
    // "Pay <name>": record a payment you made toward what you owe them.
    onPay: () -> Unit = {},
    // The group filter, limited to groups this person shares with you; empty hides the bar.
    scopeOptions: List<ScopeOption> = emptyList(),
    scope: PeopleScope = PeopleScope.All,
    onSelectScope: (PeopleScope) -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val paymentSheets = rememberPaymentEditState()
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
            // Both directions on one timeline, newest first; the amount's color says which way it runs.
            val timeline =
                (person.expenses.map { it to false } + person.youOweExpenses.map { it to true })
                    .sortedWith(compareByDescending<Pair<PersonExpense, Boolean>> { it.first.expenseDate }.thenBy { it.first.expenseId })
            val byMonth = timeline.groupBy { monthLabel(it.first.expenseDate) }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "hero") { Hero(person, inScope, onRecordPayment, onPay) }
                if (payments.isNotEmpty()) {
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
                if (scope == PeopleScope.All) {
                    item(key = "names") { NamesCard(person, onLinkMatch, onRuleOut, onUnlink, onLinkOtherNames) }
                }
                byMonth.forEach { (month, expenses) ->
                    item(key = "m-$month") {
                        Text(
                            month.uppercase(),
                            style = t.sectionLabel.copy(color = c.ink3),
                            modifier = Modifier.padding(top = 10.dp, start = 4.dp),
                        )
                    }
                    items(expenses, key = { (e, out) -> (if (out) "o-" else "e-") + e.groupId + e.expenseId }) { (e, out) ->
                        ExpenseRow(e, youOwe = out, showGroup = scope !is PeopleScope.Group) { onOpenExpense(e) }
                    }
                }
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

/** "Owes you" with Record payment and "You owe" with Pay <name>: two cards, never one netted figure (D4). */
@Composable
private fun Hero(
    person: Person,
    inScope: String,
    onRecordPayment: () -> Unit,
    onPay: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!person.owesYou && !person.youOweThem) {
            EvCard(padded = true) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    EvAvatar(person.name, size = AvatarSize.Md)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("All settled$inScope", style = t.caption.copy(color = c.ink3))
                        Text("Nothing owed", style = t.screenTitle.copy(color = c.ink2, fontWeight = FontWeight.ExtraBold))
                    }
                }
            }
        }
        if (person.owesYou) {
            BalanceCard("Owes you$inScope", person.totals, c.settled, "Record payment", ButtonVariant.Primary, onRecordPayment)
        }
        if (person.youOweThem) {
            BalanceCard("You owe$inScope", person.youOweTotals, c.owe, "Pay ${capitalizeName(person.name)}", ButtonVariant.Secondary, onPay)
        }
    }
}

@Composable
private fun BalanceCard(
    label: String,
    totals: Map<String, Long>,
    tint: Color,
    action: String,
    variant: ButtonVariant,
    onAction: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(padded = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = t.caption.copy(color = c.ink3))
                totals.entries.sortedByDescending { it.value }.forEachIndexed { i, (cur, v) ->
                    Text(
                        moneySubunits(v, cur),
                        style = (if (i == 0) t.screenTitle else t.rowValue).copy(color = tint, fontWeight = FontWeight.ExtraBold),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            EvButton(onClick = onAction, variant = variant, small = true, fillMaxWidth = false) { Text(action) }
        }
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

@Composable
private fun ExpenseRow(
    e: PersonExpense,
    youOwe: Boolean,
    showGroup: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(padded = true, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(34.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(e.expenseDate.takeLast(2).trimStart('0'), style = t.rowTitle)
                Text(monthShort(e.expenseDate), style = t.micro.copy(color = c.ink3))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(e.title, style = t.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val where =
                    if (!showGroup) {
                        null
                    } else if (e.isQuick) {
                        "One-time"
                    } else {
                        e.groupName
                    }
                val direction = if (youOwe) "You owe" else "Owes you"
                Text(
                    listOfNotNull(direction, where, e.alias?.let { "as ${capitalizeName(it)}" }).joinToString(" · "),
                    style = t.caption.copy(color = c.ink3),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                moneySubunits(e.amountSubunits, e.currency),
                style = t.rowValue.copy(color = if (youOwe) c.owe else c.settled, fontWeight = FontWeight.Bold),
            )
        }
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
