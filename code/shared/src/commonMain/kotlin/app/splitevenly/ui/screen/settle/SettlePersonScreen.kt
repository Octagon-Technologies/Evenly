package app.splitevenly.ui.screen.settle

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.settlement.NetLine
import app.splitevenly.domain.settlement.NetPayment
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvCheck
import app.splitevenly.ui.components.EvDivider
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.screen.people.NetStatement
import app.splitevenly.ui.screen.people.owesLabel
import app.splitevenly.ui.theme.EvenlyTheme

/** One open expense between the viewer and the person, checkable on the settle screen. */
data class SettleLineUi(
    val line: NetLine,
    val title: String,
    /** The day, plus the group when the screen spans several. */
    val meta: String,
)

/** One of the payee's payment handles. */
data class PeerPaymentHandle(
    val app: PaymentApp,
    val label: String,
    val handle: String,
)

/** Human label for a payment app. */
val PaymentApp.appLabel: String
    get() =
        when (this) {
            PaymentApp.VENMO -> "Venmo"
            PaymentApp.CASH_APP -> "Cash App"
            PaymentApp.PAYPAL -> "PayPal"
            PaymentApp.ZELLE -> "Zelle"
        }

/** What the settle button says: "Pay Cynthia" when the viewer owes on balance, otherwise "Record payment". */
internal fun settleAction(
    net: NetPayment,
    name: String,
): String = if (net.viewerPays) "Pay $name" else "Record payment"

/** The one amount under the two sides: "You pay Cynthia" or "Cynthia pays you". */
internal fun settleResult(
    net: NetPayment,
    name: String,
): String =
    when {
        net.netSubunits == 0L -> "You're even"
        net.viewerPays -> "You pay $name"
        else -> "$name pays you"
    }

/** Why the ticked expenses can't be settled, or null when they can. Said on tap; the button stays live. */
internal fun settleProblem(net: NetPayment): String? =
    when {
        net.lines.isEmpty() -> "Tick at least one expense."
        net.netSubunits == 0L -> "These cancel out, so there is nothing to pay. Tick more to settle."
        else -> null
    }

/**
 * Settle with a person (N7): both directions with ticks, the one amount they come to, and one button. The
 * amount is fixed here and follows the ticks; paying less of it happens on the payment sheet that
 * [onContinue] opens. Wired via SettlePersonRoute.
 */
@Composable
fun SettlePersonScreen(
    peerName: String,
    currency: String,
    lines: List<SettleLineUi>,
    onBack: () -> Unit,
    onContinue: (NetPayment) -> Unit,
    currencies: List<String> = listOf(currency),
    onSelectCurrency: (String) -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var unticked by remember(currency) { mutableStateOf(emptySet<String>()) }
    var problem by remember(currency) { mutableStateOf<String?>(null) }
    val net = remember(lines, unticked) { NetPayment(lines.map { it.line }.filter { it.expenseId !in unticked }) }
    // The larger side first. Decided by everything open, so the lists don't swap places as you untick.
    val youOweFirst = remember(lines) { NetPayment(lines.map { it.line }).viewerPays }
    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
        EvTopBar("Settle with $peerName", navIcon = { EvIconButton(EvIcons.Back, onBack) })
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (currencies.size > 1) CurrencyChips(currencies, currency, onSelectCurrency)
            if (lines.isEmpty()) {
                Text("Nothing to settle with $peerName.", style = EvenlyTheme.text.body.copy(color = c.ink2))
            } else {
                for (youOwe in listOf(youOweFirst, !youOweFirst)) {
                    SettleChecklist(
                        owesLabel(peerName, youOwe),
                        lines.filter { it.line.youOwe == youOwe },
                        unticked,
                        currency,
                    ) { id ->
                        unticked = if (id in unticked) unticked - id else unticked + id
                        problem = null
                    }
                }
                SettleTotal(peerName, net, currency)
            }
        }
        if (lines.isNotEmpty()) {
            EvDivider()
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                problem?.let { Text(it, style = EvenlyTheme.text.caption.copy(color = c.danger)) }
                EvButton(settleAction(net, peerName), {
                    problem = settleProblem(net)
                    if (problem == null) onContinue(net)
                })
            }
        }
    }
}

@Composable
private fun SettleTotal(
    peerName: String,
    net: NetPayment,
    currency: String,
) {
    val t = EvenlyTheme.text
    EvCard(padded = true) {
        if (net.youOweSubunits > 0 && net.theyOweSubunits > 0) {
            NetStatement(peerName, net.viewerPays, net.youOweSubunits, net.theyOweSubunits, currency)
            Spacer(Modifier.height(10.dp))
            EvDivider()
            Spacer(Modifier.height(10.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                settleResult(net, peerName),
                style = t.body.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Text(moneySubunits(net.netSubunits, currency), style = t.screenTitle.copy(fontWeight = FontWeight.ExtraBold))
        }
    }
}

@Composable
private fun SettleChecklist(
    title: String,
    lines: List<SettleLineUi>,
    unticked: Set<String>,
    currency: String,
    onToggle: (String) -> Unit,
) {
    if (lines.isEmpty()) return
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = t.caption.copy(color = c.ink2, fontWeight = FontWeight.SemiBold))
        EvCard {
            lines.forEachIndexed { i, s ->
                val on = s.line.expenseId !in unticked
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(if (i > 0) Modifier.topHairline(c.border) else Modifier)
                        .clickable { onToggle(s.line.expenseId) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EvCheck(on)
                    Column(Modifier.weight(1f)) {
                        Text(
                            s.title,
                            style = t.body.copy(color = if (on) c.ink else c.ink3),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(s.meta, style = t.caption.copy(color = c.ink3), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(moneySubunits(s.line.amountSubunits, currency), style = t.rowValue.copy(color = if (on) c.ink else c.ink3))
                }
            }
        }
    }
}

@Composable
private fun CurrencyChips(
    currencies: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val c = EvenlyTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        currencies.forEach { code ->
            val on = code == selected
            Text(
                code,
                style = EvenlyTheme.text.chip.copy(color = if (on) c.onAccent else c.ink2),
                modifier =
                    Modifier
                        .background(if (on) c.blue else c.surface, RoundedCornerShape(99.dp))
                        .clickable { onSelect(code) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

@Preview
@Composable
private fun SettlePersonPreview() {
    EvenlyTheme {
        SettlePersonScreen(
            peerName = "Cynthia",
            currency = "USD",
            lines =
                listOf(
                    SettleLineUi(NetLine("g", "e1", "2026-12-10", true, 3000), "Groceries", "Dec 10"),
                    SettleLineUi(NetLine("g", "e2", "2026-12-08", true, 7000), "Hotel deposit", "Dec 8"),
                    SettleLineUi(NetLine("g", "e3", "2026-12-12", false, 5000), "Dinner at Ramiro", "Dec 12"),
                ),
            onBack = {},
            onContinue = {},
        )
    }
}
