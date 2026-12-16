package app.splitevenly.ui.screen.people

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.core.time.shortDate
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.PersonExtra
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.theme.EvenlyTheme

/** One currency of a person's balance: the difference, and the two sides it came from when both exist. */
data class PersonNetUi(
    val currency: String,
    val youOwe: Boolean,
    val netSubunits: Long,
    val youOweSubunits: Long,
    val theyOweSubunits: Long,
) {
    val bothWays: Boolean get() = youOweSubunits > 0 && theyOweSubunits > 0
}

/** [Person]'s balance per currency, largest first. Currencies that come out even are left out. */
fun personNets(person: Person): List<PersonNetUi> {
    fun ui(
        currency: String,
        net: Long,
        youOwe: Boolean,
    ) = PersonNetUi(currency, youOwe, net, person.youOweTotals[currency] ?: 0L, person.totals[currency] ?: 0L)
    return (
        person.netYouOweTotals.map { (currency, net) -> ui(currency, net, youOwe = true) } +
            person.netTotals.map { (currency, net) -> ui(currency, net, youOwe = false) }
    ).sortedByDescending { it.netSubunits }
}

/** "You owe Cynthia" or "Cynthia owes you". By name: the app never knows anyone's pronouns. */
internal fun owesLabel(
    name: String,
    youOwe: Boolean,
): String = if (youOwe) "You owe $name" else "$name owes you"

/** Why someone owes money with no expense behind it. */
internal fun paidExtraLabel(
    name: String,
    fromViewer: Boolean,
): String = if (fromViewer) "You paid extra" else "$name paid extra"

/** The answer first, then the two sides it comes from, then the one thing to do about it (N4). */
@Composable
internal fun PersonHero(
    person: Person,
    inScope: String,
    onSettle: () -> Unit,
    /** Paying ahead with nothing owed. Null when there is no group to record it in. */
    onRecordPayment: (() -> Unit)?,
    onCombine: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val name = capitalizeName(person.name)
    val nets = personNets(person)
    if (nets.isEmpty()) {
        EvCard(Modifier.fillMaxWidth(), padded = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EvAvatar(person.name, size = AvatarSize.Md)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        if (person.isEven) "You and $name are even" else "All paid up",
                        style = t.screenTitle.copy(color = c.ink2, fontWeight = FontWeight.ExtraBold),
                    )
                    val last = person.lastPayment
                    Text(
                        when {
                            person.isEven -> "What you owe each other cancels out$inScope."
                            last != null -> "Paid ${shortDate(last.settledAt)}$inScope"
                            else -> "Nothing owed$inScope"
                        },
                        style = t.caption.copy(color = c.ink3),
                    )
                }
            }
            if (onRecordPayment != null) {
                Spacer(Modifier.height(14.dp))
                EvButton("Record payment", onRecordPayment, variant = ButtonVariant.Secondary)
            }
            Spacer(Modifier.height(10.dp))
            CombineButton(onCombine)
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        EvCard(Modifier.fillMaxWidth(), padded = true) {
            nets.forEachIndexed { i, net ->
                if (i > 0) Spacer(Modifier.height(16.dp))
                Text(
                    owesLabel(name, net.youOwe) + inScope,
                    style = t.caption.copy(color = c.ink3, fontWeight = FontWeight.SemiBold),
                )
                Text(
                    moneySubunits(net.netSubunits, net.currency),
                    style = t.pageTitle.copy(color = if (net.youOwe) c.owe else c.settled, fontWeight = FontWeight.ExtraBold),
                )
                if (net.bothWays) {
                    Spacer(Modifier.height(8.dp))
                    NetStatement(name, net.youOwe, net.youOweSubunits, net.theyOweSubunits, net.currency)
                }
                person.extras.filter { it.currency == net.currency }.forEach { ExtraStatement(name, it, onlyExtra(person, it)) }
            }
        }
        EvButton("Settle up", onSettle)
        CombineButton(onCombine)
    }
}

/** Sits with the total, not below the history: a split total is what makes someone look for it. */
@Composable
private fun CombineButton(onClick: () -> Unit) {
    EvButton("Same person as someone else?", onClick, variant = ButtonVariant.Secondary)
}

/** Nothing but [extra] is open in its currency, so it is the whole reason for the amount above it. */
private fun onlyExtra(
    person: Person,
    extra: PersonExtra,
): Boolean = (person.expenses + person.youOweExpenses).none { !it.isExtra && it.currency == extra.currency }

@Composable
private fun ExtraStatement(
    name: String,
    extra: PersonExtra,
    isWholeAmount: Boolean,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text

    fun money(subunits: Long) = moneySubunits(subunits, extra.currency)
    Spacer(Modifier.height(8.dp))
    if (!isWholeAmount) {
        val who = if (extra.fromViewer) "you" else name
        Text("Includes ${money(extra.leftSubunits)} $who paid extra.", style = t.caption.copy(color = c.ink2))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        StatementLine(paidExtraLabel(name, extra.fromViewer), money(extra.paidSubunits), c.ink)
        val used = extra.usedOn
        if (used.size > MAX_USED_ON) {
            StatementLine("Used on ${used.size} expenses", "− " + money(used.sumOf { it.coveredSubunits }), c.ink2)
        } else {
            used.forEach { StatementLine("Used on ${it.title}", "− " + money(it.coveredSubunits), c.ink2) }
        }
        Text(subtractedNextTime(name, extra.fromViewer), style = t.caption.copy(color = c.ink3))
    }
}

private const val MAX_USED_ON = 3

/** The two sides, larger first, the smaller one marked as coming off it. */
@Composable
internal fun NetStatement(
    name: String,
    youOweMore: Boolean,
    youOweSubunits: Long,
    theyOweSubunits: Long,
    currency: String,
) {
    val c = EvenlyTheme.colors

    fun amount(youOwe: Boolean) = moneySubunits(if (youOwe) youOweSubunits else theyOweSubunits, currency)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        StatementLine(owesLabel(name, youOweMore), amount(youOweMore), if (youOweMore) c.owe else c.settled)
        StatementLine(owesLabel(name, !youOweMore), "− " + amount(!youOweMore), if (youOweMore) c.settled else c.owe)
    }
}

@Composable
private fun StatementLine(
    label: String,
    amount: String,
    tint: Color,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = t.body.copy(color = c.ink2), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text(amount, style = t.rowValue.copy(color = tint, fontWeight = FontWeight.SemiBold))
    }
}
