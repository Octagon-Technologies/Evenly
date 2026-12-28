package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.core.time.shortDate
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.PeopleSummary
import app.splitevenly.domain.fx.CombinedBalance
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.SameNameCard
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvEmptyState
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.theme.EvenlyTheme

/** "$150.00" or "$150.00 + KES 2,000.00": currencies are listed, never added together. */
fun totalsText(totals: Map<String, Long>): String =
    totals.entries.sortedByDescending { it.value }.joinToString(" + ") { (cur, v) -> moneySubunits(v, cur) }

/**
 * The People tab: who owes you and who you owe, for the group the filter is set to
 * (`design/brainstorm/unified-balances.html`). [summary] null means the first pull has not landed yet, so the
 * page stays blank rather than claiming nobody owes anyone.
 */
@Composable
fun PeopleListScreen(
    summary: PeopleSummary?,
    userName: String,
    onOpenPerson: (String) -> Unit,
    onOpenSettings: () -> Unit,
    sameNameCards: List<SameNameCard> = emptyList(),
    onLinkCard: (SameNameCard) -> Unit = {},
    onDismissCard: (SameNameCard) -> Unit = {},
    loadFailure: ListReadiness.Failed? = null,
    onRetry: () -> Unit = {},
    scopeOptions: List<ScopeOption> = listOf(ScopeOption(PeopleScope.All)),
    onSelectScope: (PeopleScope) -> Unit = {},
    paymentCount: Int = 0,
    onOpenPayments: () -> Unit = {},
    // A group's Balances tab (D3): the same screen fixed to one group, with Back, the group as a chip and
    // "See all groups" instead of the filter. [topContent] carries the group's double-payment alerts.
    inGroup: InGroupBalances? = null,
    topContent: @Composable () -> Unit = {},
    /** Each person's balance in [currency], by `Person.key`. Missing keys stay per currency. */
    shown: Map<String, CombinedBalance> = emptyMap(),
    /** The one currency the rows and both totals show in; null until the rates are read. */
    currency: String? = null,
    /** Opens the currency picker; null when there is nothing to convert, and the button is left out. */
    onPickCurrency: (() -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var earlierOpen by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(c.page)) {
        if (inGroup != null) {
            EvTopBar(
                title = "Balances",
                navIcon = { EvIconButton(EvIcons.Back, onClick = inGroup.onBack) },
                actions = { if (currency != null && onPickCurrency != null) ShowInChip(currency, onPickCurrency) },
                showDivider = false,
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "${inGroup.groupEmoji}  ${inGroup.groupName}",
                    style = t.chip.copy(color = c.blueText),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .background(c.blueTint, RoundedCornerShape(99.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    "See all groups",
                    style = t.buttonSmall.copy(color = c.blueText),
                    modifier = Modifier.clickable(onClick = inGroup.onSeeAllGroups).padding(vertical = 6.dp),
                )
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("People", modifier = Modifier.weight(1f), style = t.pageTitle.copy(fontWeight = FontWeight.ExtraBold))
                if (currency != null && onPickCurrency != null) {
                    ShowInChip(currency, onPickCurrency)
                    Spacer(Modifier.width(12.dp))
                }
                EvAvatar(userName, me = true, size = AvatarSize.Md, onClick = onOpenSettings)
            }
        }
        when {
            summary == null && loadFailure != null -> {
                EvEmptyState(
                    title = "Couldn't load People",
                    text = if (loadFailure.offline) "Check your connection and try again." else "Try again to load your balances.",
                    icon = EvIcons.Users,
                    ctaText = "Try again",
                    onCta = onRetry,
                )
            }

            summary == null -> {
                Unit
            }

            else -> {
                val scopeName = inGroup?.groupName ?: scopeOptions.firstOrNull { it.scope == summary.scope }?.let(::scopeLabel)
                val inScope = if (summary.scope == PeopleScope.All || scopeName == null) "" else " in $scopeName"
                val empty = summary.owing.isEmpty() && summary.youOwe.isEmpty() && summary.settled.isEmpty()
                if (inGroup == null && (scopeOptions.size > 1 || summary.scope != PeopleScope.All)) {
                    PeopleScopeBar(
                        scopeOptions,
                        summary.scope,
                        onSelectScope,
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    )
                }
                if (empty) {
                    // Scrolls although it fits, so a group's Balances tab can still be pulled to refresh.
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Box(Modifier.padding(horizontal = 16.dp)) { topContent() }
                        EvEmptyState(
                            title = if (summary.scope == PeopleScope.All) "Nobody owes anyone" else "All settled here",
                            text =
                                if (summary.scope == PeopleScope.All) {
                                    "When someone owes you or you owe them in any group, they show up here."
                                } else {
                                    "No one owes anyone$inScope right now."
                                },
                            icon = EvIcons.Users,
                        )
                    }
                    return@Column
                }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "top") { topContent() }
                    val scopeChip =
                        when {
                            summary.scope == PeopleScope.All -> ""
                            inGroup != null -> "${inGroup.groupEmoji}  ${inGroup.groupName}"
                            else -> scopeName.orEmpty()
                        }
                    item(key = "totals") { TotalCards(listTotals(summary, shown), currency, scopeChip) }
                    // Linking names is about the whole person, so its prompts only show on All groups.
                    val cards = if (summary.scope == PeopleScope.All) sameNameCards else emptyList()
                    items(cards, key = { "same-" + it.key }) { card ->
                        SameNameCardView(
                            card = card,
                            onDismiss = { onDismissCard(card) },
                            onLink = { onLinkCard(card) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                    val (owing, youOwe) = owingSections(summary, shown)
                    if (owing.isNotEmpty()) {
                        item(key = "owe-label") { SectionLabel("Owe you") }
                    }
                    items(owing, key = { "in-" + it.key }) { person ->
                        PersonRow(person, youOwe = false, summary.scope, shown[person.key]) { onOpenPerson(person.key) }
                    }
                    if (youOwe.isNotEmpty()) {
                        item(key = "you-owe-label") { SectionLabel("You owe") }
                    }
                    items(youOwe, key = { "out-" + it.key }) { person ->
                        PersonRow(person, youOwe = true, summary.scope, shown[person.key]) { onOpenPerson(person.key) }
                    }
                    if (summary.settled.isNotEmpty()) {
                        item(key = "paid-label") { SectionLabel("Paid up") }
                    }
                    items(summary.settledRecently, key = { "s-" + it.key }) { person -> PaidUpRow(person) { onOpenPerson(person.key) } }
                    if (summary.settledEarlier.isNotEmpty()) {
                        item(key = "earlier-header") {
                            SectionToggle("Earlier · ${summary.settledEarlier.size}", earlierOpen) { earlierOpen = !earlierOpen }
                        }
                        if (earlierOpen) {
                            items(
                                summary.settledEarlier,
                                key = { "s-" + it.key },
                            ) { person -> PaidUpRow(person) { onOpenPerson(person.key) } }
                        }
                    }
                    if (paymentCount > 0) {
                        item(key = "payments") { PaymentsRow(paymentCount, onOpenPayments) }
                    }
                }
            }
        }
    }
}

/** What the People list needs to stand in for a group's Balances tab. */
data class InGroupBalances(
    val groupName: String,
    val groupEmoji: String,
    val onBack: () -> Unit,
    val onSeeAllGroups: () -> Unit,
)

/**
 * "Owed to you" and "You owe" side by side, each the rows under it added up (owner, 2026-12-27: two currencies
 * stacked in one card read as one amount and its conversion), naming the scope in a chip when filtered (D5).
 * Labels are ink, not grey, and the scope is a chip rather than a grey "in Dummy" line (owner, 2026-12-18,
 * `design/brainstorm/balances-labels-ink.html` option A).
 */
@Composable
private fun TotalCards(
    totals: ListTotals,
    currency: String?,
    scopeChip: String,
) {
    val c = EvenlyTheme.colors
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TotalCard("Owed to you", scopeChip, totals.owedToYou, currency, c.settled, Modifier.weight(1f))
        TotalCard("You owe", scopeChip, totals.youOwe, currency, c.owe, Modifier.weight(1f))
    }
}

@Composable
private fun TotalCard(
    label: String,
    scopeChip: String,
    totals: Map<String, Long>,
    currency: String?,
    tint: Color,
    modifier: Modifier,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(modifier.fillMaxHeight(), padded = true) {
        Text(label, style = t.caption.copy(color = c.ink, fontWeight = FontWeight.SemiBold))
        // A neutral chip, so it doesn't compete with the blue group chip above; a long name shortens inside it.
        if (scopeChip.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                scopeChip,
                style = t.chip.copy(color = c.ink),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .background(c.surface, RoundedCornerShape(99.dp))
                        .border(1.dp, c.border, RoundedCornerShape(99.dp))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        if (totals.isEmpty()) {
            Text(moneySubunits(0, currency ?: "USD"), style = t.screenTitle.copy(color = c.ink3, fontWeight = FontWeight.ExtraBold))
        }
        // A second line is money with no rate, so the "+" keeps it from reading as the first line converted.
        totals.entries.sortedWith(compareBy({ it.key != currency }, { -it.value })).forEachIndexed { i, (cur, v) ->
            val style = if (i == 0) t.screenTitle else t.rowValue
            // Shrinks to one line: half the screen is too narrow for "KES 1,341,942.10", which broke mid-number.
            Text(
                (if (i == 0) "" else "+ ") + moneySubunits(v, cur),
                style = style.copy(color = tint, fontWeight = FontWeight.ExtraBold),
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.5.sp, maxFontSize = style.fontSize),
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    val t = EvenlyTheme.text
    Text(text.uppercase(), style = t.sectionLabel, modifier = Modifier.padding(top = 6.dp, start = 4.dp))
}

/** The way into every payment you made or received in this scope. */
@Composable
private fun PaymentsRow(
    count: Int,
    onOpen: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(padded = true, onClick = onOpen, modifier = Modifier.padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Payments", style = t.rowTitle, modifier = Modifier.weight(1f))
            Text("$count", style = t.caption.copy(color = c.ink3))
            Spacer(Modifier.width(6.dp))
            EvIcon(EvIcons.ChevR, size = 16.dp, tint = c.ink3)
        }
    }
}

/**
 * Who goes under "Owe you" and who under "You owe". A person with a [shown] total sits once, by its sign; anyone
 * else keeps the per-currency placement, which can put them in both when two currencies run opposite ways.
 */
private fun owingSections(
    summary: PeopleSummary,
    shown: Map<String, CombinedBalance>,
): Pair<List<Person>, List<Person>> {
    fun combined(p: Person) = shown[p.key]?.takeIf { it.totalSubunits != 0L }
    val everyone = (summary.owing + summary.youOwe).distinctBy { it.key }
    val owing = everyone.filter { p -> combined(p)?.let { it.totalSubunits > 0 } ?: (p in summary.owing) }
    val youOwe = everyone.filter { p -> combined(p)?.let { it.totalSubunits < 0 } ?: (p in summary.youOwe) }
    return owing to youOwe
}

internal data class ListTotals(
    val owedToYou: Map<String, Long>,
    val youOwe: Map<String, Long>,
)

/**
 * What the two total cards say: the rows of [owingSections] added up, per currency. With everyone in [shown] that
 * is one figure a side, plus any currency that had no rate. The rows are summed rather than the ledger converted
 * afresh, so the cards match the list to the subunit.
 */
internal fun listTotals(
    summary: PeopleSummary,
    shown: Map<String, CombinedBalance>,
): ListTotals {
    val owed = mutableMapOf<String, Long>()
    val owe = mutableMapOf<String, Long>()

    fun add(
        currency: String,
        signed: Long,
    ) {
        if (signed > 0L) owed[currency] = (owed[currency] ?: 0L) + signed
        if (signed < 0L) owe[currency] = (owe[currency] ?: 0L) - signed
    }
    (summary.owing + summary.youOwe).distinctBy { it.key }.forEach { p ->
        val balance = shown[p.key]?.takeIf { it.totalSubunits != 0L }
        if (balance != null) {
            add(balance.target, balance.totalSubunits)
            balance.unconverted.forEach { add(it.currency, it.netSubunits) }
        } else {
            p.netTotals.forEach { (currency, amount) -> add(currency, amount) }
            p.netYouOweTotals.forEach { (currency, amount) -> add(currency, -amount) }
        }
    }
    return ListTotals(owed, owe)
}

/** A person's row: name, their groups as pills (see [GroupPillRow]), and the amount. */
@Composable
private fun PersonRow(
    person: Person,
    youOwe: Boolean,
    scope: PeopleScope,
    shownBalance: CombinedBalance?,
    onOpen: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val shown = shownBalance?.takeIf { it.totalSubunits != 0L }
    val totals =
        if (shown != null) {
            person.netTotals + person.netYouOweTotals
        } else if (youOwe) {
            person.netYouOweTotals
        } else {
            person.netTotals
        }
    // Only the groups behind this row: the same person can have a row per section in different currencies.
    val groups = person.netGroups.filter { it.group.currency in totals }
    val tint = if (youOwe) c.owe else c.settled
    // Filtered to one group, the group is already on screen: say how many expenses instead.
    val open = (person.expenses + person.youOweExpenses).filter { it.currency in totals }
    val pills =
        if (open.isNotEmpty() && open.all { it.isExtra }) {
            listOf(GroupPill(null, paidExtraLabel(capitalizeName(person.name), fromViewer = !youOwe)))
        } else if (scope is PeopleScope.Group) {
            val n = open.filterNot { it.isExtra }.distinctBy { it.expenseId }.size
            val paidExtra =
                person.extras
                    .filter { it.currency in totals }
                    .groupBy(
                        { it.currency },
                    ) { it.leftSubunits }
                    .mapValues { it.value.sum() }
            val count = if (n == 1) "1 expense" else "$n expenses"
            listOf(GroupPill(null, if (paidExtra.isEmpty()) count else "$count + ${totalsText(paidExtra)} paid extra"))
        } else {
            groups
                .map { if (it.group.isQuick) GroupPill(QUICK_EMOJI, "One-time") else GroupPill(it.group.groupEmoji, it.group.groupName) }
                .distinctBy { it.text }
        }
    EvCard(padded = true, onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EvAvatar(person.name, size = AvatarSize.Md)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        capitalizeName(person.name),
                        style = t.rowTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (person.sameNameMatches.isNotEmpty() && scope == PeopleScope.All) {
                        Spacer(Modifier.width(6.dp))
                        Box(Modifier.size(7.dp).background(c.blueText, CircleShape))
                    }
                }
                Spacer(Modifier.height(5.dp))
                GroupPillRow(pills)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                // The direction in words on every row: color alone can't carry it.
                Text(if (youOwe) "you owe" else "owes you", style = t.caption.copy(color = tint))
                if (shown != null) {
                    Text(
                        moneySubunits(kotlin.math.abs(shown.totalSubunits), shown.target),
                        style = t.rowValue.copy(color = tint, fontWeight = FontWeight.Bold),
                    )
                    if (shown.unconverted.isNotEmpty()) {
                        Text(
                            "and " + shown.unconverted.joinToString(" · ") { moneySubunits(kotlin.math.abs(it.netSubunits), it.currency) },
                            style = t.caption.copy(color = c.ink3),
                        )
                    }
                } else {
                    totals.entries.sortedByDescending { it.value }.forEach { (cur, v) ->
                        Text(moneySubunits(v, cur), style = t.rowValue.copy(color = tint, fontWeight = FontWeight.Bold))
                    }
                }
            }
        }
    }
}

/** A one-time split's pill: the same receipt the Home card draws for it. */
private const val QUICK_EMOJI = "🧾"

/** Someone with nothing owed either way: what they last paid or were paid, greyed so it never reads as a balance. */
@Composable
private fun PaidUpRow(
    person: Person,
    onOpen: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val paid = person.lastPayment?.takeIf { !person.isEven }
    EvCard(padded = true, onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EvAvatar(person.name, size = AvatarSize.Md, modifier = Modifier.alpha(0.5f))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(capitalizeName(person.name), style = t.rowTitle.copy(color = c.ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when {
                        paid != null -> "Paid ${shortDate(paid.settledAt)}"
                        person.isEven -> "You're even"
                        else -> "Nothing owed"
                    },
                    style = t.caption.copy(color = c.ink3),
                )
            }
            if (paid != null) {
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text("paid", style = t.caption.copy(color = c.ink3))
                    Text(
                        moneySubunits(paid.amountSubunits, paid.currency),
                        style = t.rowValue.copy(color = c.ink3, fontWeight = FontWeight.Bold),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SectionToggle(
    label: String,
    open: Boolean,
    onToggle: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EvIcon(EvIcons.ChevR, size = 16.dp, tint = c.ink3, modifier = Modifier.rotate(if (open) 90f else 0f))
        Spacer(Modifier.width(6.dp))
        Text(label.uppercase(), style = t.sectionLabel)
    }
}
