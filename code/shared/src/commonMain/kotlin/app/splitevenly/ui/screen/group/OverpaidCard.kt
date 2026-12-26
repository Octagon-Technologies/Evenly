package app.splitevenly.ui.screen.group

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** Extra money between the viewer and one person in this group, in one currency. */
data class OverpaidUi(
    val personKey: String,
    val name: String,
    /** The viewer paid it, so it is owed to them. */
    val youPaid: Boolean,
    val currency: String,
    val amountSubunits: Long,
)

/**
 * Who overpaid, what the viewer owes back first. Read from the same [Person] the Balances tab shows, so this
 * card plus the expenses below it always add up to that balance.
 */
fun buildOverpaid(people: List<Person>): List<OverpaidUi> =
    people
        .flatMap { p ->
            p.extras.map { OverpaidUi(p.key, capitalizeName(p.name), it.fromViewer, it.currency, it.leftSubunits) }
        }.sortedWith(compareBy<OverpaidUi> { it.youPaid }.thenByDescending { it.amountSubunits }.thenBy { it.name })

/** "Cynthia paid you extra", "3 people paid you extra", "You and Cynthia paid extra". */
internal fun overpaidSummary(overpaid: List<OverpaidUi>): String {
    val others = overpaid.filterNot { it.youPaid }.distinctBy { it.personKey }
    val who = if (others.size == 1) others.single().name else "${others.size} people"
    return when {
        others.isEmpty() -> "You paid extra"
        overpaid.any { it.youPaid } -> "You and $who paid extra"
        else -> "$who paid you extra"
    }
}

private val CardShape = RoundedCornerShape(14.dp)

/**
 * The part of the balance that has no expense behind it (`docs/features/overpayments.md`). The closed header
 * already carries the amount, so a balance bigger than the expenses listed is explained without a tap.
 */
@Composable
internal fun OverpaidCard(
    overpaid: List<OverpaidUi>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onPayBack: (OverpaidUi) -> Unit,
) {
    val c = EvenlyTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(CardShape)
            .background(c.page)
            .border(1.dp, c.border, CardShape)
            .animateContentSize(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(c.credit.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) { EvIcon(EvIcons.Wallet, size = 20.dp, tint = c.credit) }
            TitleAndSub("Overpaid", overpaidSummary(overpaid), Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Never summed across currencies: one line per direction and currency.
                    overpaid.groupBy { it.youPaid to it.currency }.forEach { (key, rows) ->
                        Stake(youPaid = key.first, moneySubunits(rows.sumOf { it.amountSubunits }, key.second))
                    }
                }
                EvIcon(if (expanded) EvIcons.ChevU else EvIcons.ChevD, size = 16.dp, tint = c.ink3)
            }
        }
        if (expanded) {
            overpaid.forEach { o ->
                val amount = moneySubunits(o.amountSubunits, o.currency)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .topHairline(c.border)
                        .background(c.surface)
                        .heightIn(min = 60.dp)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EvAvatar(o.name, size = AvatarSize.Md)
                    TitleAndSub(o.name, if (o.youPaid) "You paid $amount extra" else "Paid you $amount extra", Modifier.weight(1f))
                    if (o.youPaid) {
                        Stake(youPaid = true, amount)
                    } else {
                        EvButton("Pay back", { onPayBack(o) }, variant = ButtonVariant.Secondary, small = true, fillMaxWidth = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun TitleAndSub(
    title: String,
    sub: String,
    modifier: Modifier,
) {
    val c = EvenlyTheme.colors
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(sub, style = MaterialTheme.typography.bodyMedium, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The same trailing figure an expense row has, so the two read as one column that adds up. */
@Composable
private fun Stake(
    youPaid: Boolean,
    amount: String,
) {
    val c = EvenlyTheme.colors
    val tint = if (youPaid) c.settled else c.ink
    Column(horizontalAlignment = Alignment.End) {
        Text(if (youPaid) "you're owed" else "you owe", color = tint, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        Text(amount, color = tint, fontFamily = EvenlyTheme.monoFamily, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Preview
@Composable
private fun OverpaidCardPreview() {
    EvenlyTheme {
        OverpaidCard(
            listOf(OverpaidUi("c", "Cynthia", youPaid = false, "USD", 788), OverpaidUi("p", "Purity", youPaid = true, "USD", 600)),
            expanded = true,
            onToggle = {},
            onPayBack = {},
        )
    }
}
