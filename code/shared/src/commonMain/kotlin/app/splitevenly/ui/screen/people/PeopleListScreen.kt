package app.splitevenly.ui.screen.people

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import app.splitevenly.core.time.shortDate
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.people.GroupNet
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
    /** Each person's balance in the currency picked for them, by `Person.key`. Missing keys stay per currency. */
    shown: Map<String, CombinedBalance> = emptyMap(),
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var earlierOpen by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(c.page)) {
        if (inGroup != null) {
            EvTopBar(title = "Balances", navIcon = { EvIconButton(EvIcons.Back, onClick = inGroup.onBack) }, showDivider = false)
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
                    return@Column
                }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "top") { topContent() }
                    item(key = "totals") { TotalCards(summary, inScope) }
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

/** "Owed to you" and "You owe" side by side, each per currency, each naming the scope when filtered (D5). */
@Composable
private fun TotalCards(
    summary: PeopleSummary,
    inScope: String,
) {
    val c = EvenlyTheme.colors
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TotalCard("Owed to you", inScope, summary.totals, c.settled, Modifier.weight(1f))
        TotalCard("You owe", inScope, summary.youOweTotals, c.owe, Modifier.weight(1f))
    }
}

@Composable
private fun TotalCard(
    label: String,
    inScope: String,
    totals: Map<String, Long>,
    tint: Color,
    modifier: Modifier,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(modifier.fillMaxHeight(), padded = true) {
        Text(label, style = t.caption.copy(color = c.ink3, fontWeight = FontWeight.SemiBold), maxLines = 1)
        // The scope gets its own line so a long group name shortens instead of cutting the label in half.
        if (inScope.isNotEmpty()) {
            Text(inScope.trim(), style = t.caption.copy(color = c.ink3), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(4.dp))
        if (totals.isEmpty()) {
            Text(moneySubunits(0, "USD"), style = t.screenTitle.copy(color = c.ink3, fontWeight = FontWeight.ExtraBold))
        }
        // One line per currency, largest first: never added together.
        totals.entries.sortedByDescending { it.value }.forEachIndexed { i, (cur, v) ->
            Text(
                moneySubunits(v, cur),
                style = (if (i == 0) t.screenTitle else t.rowValue).copy(color = tint, fontWeight = FontWeight.ExtraBold),
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Text(text.uppercase(), style = t.sectionLabel.copy(color = c.ink3), modifier = Modifier.padding(top = 6.dp, start = 4.dp))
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

/** The grey group line: up to two group names, then a blue "+N more" that opens every group in place. */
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
    var expanded by rememberSaveable(person.key, youOwe) { mutableStateOf(false) }
    // Filtered to one group, the group is already on screen: say how many expenses instead.
    val open = (person.expenses + person.youOweExpenses).filter { it.currency in totals }
    val names =
        if (open.isNotEmpty() && open.all { it.isExtra }) {
            listOf(paidExtraLabel(capitalizeName(person.name), fromViewer = !youOwe))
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
            listOf(if (paidExtra.isEmpty()) count else "$count + ${totalsText(paidExtra)} paid extra")
        } else {
            groups.map { if (it.group.isQuick) "One-time" else it.group.groupName }.distinct()
        }
    val extra = names.size - 2
    EvCard(padded = true, onClick = onOpen, modifier = Modifier.animateContentSize()) {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        names.take(2).joinToString(", "),
                        style = t.caption.copy(color = c.ink3),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (extra > 0) {
                        Text(
                            if (expanded) "  Show less" else "  +$extra more",
                            style = t.caption.copy(color = c.blueText, fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            modifier = Modifier.clickable { expanded = !expanded },
                        )
                    }
                }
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
        if (expanded && extra > 0) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                groups.forEach { GroupLine(it, offsets = it.owesYou == youOwe) }
            }
        }
    }
}

/** One group's part of the row's amount. [offsets] marks a group that runs the other way and comes off it. */
@Composable
private fun GroupLine(
    net: GroupNet,
    offsets: Boolean,
) {
    val g = net.group
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "${g.groupEmoji}  ${g.groupName}",
            style = t.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        g.alias?.let { Text("  as $it", style = t.caption.copy(color = c.ink3), maxLines = 1) }
        Spacer(Modifier.weight(1f))
        Text(
            (if (offsets) "− " else "") + moneySubunits(net.amountSubunits, g.currency),
            style = t.rowValue.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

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
        Text(label.uppercase(), style = t.sectionLabel.copy(color = c.ink3))
    }
}
