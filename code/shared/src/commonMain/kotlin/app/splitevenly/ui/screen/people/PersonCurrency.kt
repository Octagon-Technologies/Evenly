package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.fx.CombinedBalance
import app.splitevenly.domain.fx.CurrencyNames
import app.splitevenly.domain.fx.CurrencyPart
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.formatAmount
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.theme.EvenlyTheme
import kotlin.math.abs

/** A person's balance in the currency picked for them, and the two ways to change or explain it. */
data class ShownBalanceUi(
    val balance: CombinedBalance,
    val onPickCurrency: () -> Unit,
    val onShowRates: () -> Unit,
)

/** "1 USD = 129.20 KES", always with the stronger currency as the 1, so the number is never a tiny fraction. */
internal fun rateLabel(
    currency: String,
    target: String,
    rate: Double,
): String =
    if (rate < 1.0) {
        "1 $target = ${formatAmount(1.0 / rate)} $currency"
    } else {
        "1 $currency = ${formatAmount(rate)} $target"
    }

/** The labelled "Show in" field at the top of the balance card (design/brainstorm/currency-picker-options.html, C). */
@Composable
internal fun ShowInField(
    currency: String,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, c.borderStrong, shape)
            .background(c.page)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Show in", style = t.caption.copy(color = c.ink3, fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.width(10.dp))
        Text(currency, style = t.rowTitle.copy(color = c.ink))
        Text(
            ": ${CurrencyNames.nameOf(currency)}",
            style = t.body.copy(color = c.ink2),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        EvIcon(EvIcons.ChevD, size = 18.dp, tint = c.blueText)
    }
}

/** The same choice for a whole list, small enough to sit in its title row. */
@Composable
internal fun ShowInChip(
    currency: String,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(
        Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(c.blueTint)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Show in $currency", style = t.buttonSmall.copy(color = c.blueText))
        EvIcon(EvIcons.ChevD, size = 16.dp, tint = c.blueText)
    }
}

/** The rate behind the total, or how many currencies went into it, with the way into every rate. */
@Composable
internal fun RateLine(
    balance: CombinedBalance,
    onShowRates: () -> Unit,
) {
    val foreign = balance.foreign
    if (foreign.isEmpty()) return
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val only = foreign.singleOrNull()
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (only != null) {
                "Converted at ${rateLabel(only.currency, balance.target, only.rate ?: 1.0)}"
            } else {
                "Converted from ${foreign.size + if (balance.converted.size > foreign.size) 1 else 0} currencies"
            },
            style = t.caption.copy(color = c.ink3),
            modifier = Modifier.weight(1f),
        )
        Text(
            "Rates ›",
            style = t.caption.copy(color = c.blueText, fontWeight = FontWeight.Bold),
            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onShowRates).padding(4.dp),
        )
    }
}

/** Each currency with no rate, on its own "and" line in a chip, and why it isn't in the total. */
@Composable
internal fun UnconvertedLines(
    balance: CombinedBalance,
    youOweTotal: Boolean,
) {
    val parts = balance.unconverted
    if (parts.isEmpty()) return
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parts.forEach { part ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("and", style = t.body.copy(color = c.ink2, fontWeight = FontWeight.SemiBold), modifier = Modifier.width(36.dp))
                val youOwe = part.netSubunits < 0
                val shape = RoundedCornerShape(50)
                Text(
                    // A part running the other way from the total says so, or "and" would read as more of the same.
                    (if (youOwe != youOweTotal) "− " else "") + moneySubunits(abs(part.netSubunits), part.currency),
                    style = t.rowValue.copy(color = c.blueText, fontWeight = FontWeight.Bold),
                    modifier =
                        Modifier
                            .clip(shape)
                            .background(c.blueTint)
                            .border(1.dp, c.blueTint2, shape)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
        val codes = parts.map { it.currency }
        Text(
            "We don't have a rate for ${codes.joinToString(" or ")} yet, so ${if (codes.size == 1) "it isn't" else "they aren't"} " +
                "in the ${moneySubunits(abs(balance.totalSubunits), balance.target)}.",
            style = t.caption.copy(color = c.ink2),
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** Picks the currency balances show in: the ones in use first (under [usedLabel]), then every currency the app can name. */
@Composable
internal fun DisplayCurrencySheet(
    usedLabel: String,
    current: String,
    used: List<String>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var typed by remember { mutableStateOf("") }
    var dismiss by remember { mutableStateOf(false) }
    val query = typed.trim().lowercase()
    val all = remember { CurrencyNames.all }
    val matches =
        all.filter { query.isEmpty() || it.code.lowercase().contains(query) || it.name.lowercase().contains(query) }
    EvSheetScaffold(
        onDismiss = onDismiss,
        title = "Show amounts in",
        sub = "Only changes what you see.",
        dimBackground = true,
        dismissRequested = dismiss,
    ) {
        EvTextField(
            value = typed,
            onValueChange = { typed = it },
            placeholder = "Search currencies",
            leading = { EvIcon(EvIcons.Search, size = 18.dp, tint = c.ink3) },
            minHeight = 46.dp,
            imeAction = ImeAction.Done,
        )
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .padding(top = 6.dp)
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            fun pick(code: String) {
                onPick(code)
                dismiss = true
            }
            if (query.isEmpty() && used.isNotEmpty()) {
                SheetLabel(usedLabel)
                used.forEach { code -> CurrencyRow(code, code == current) { pick(code) } }
                SheetLabel("Other currencies")
            }
            matches.filter { query.isNotEmpty() || it.code !in used }.forEach { info ->
                CurrencyRow(info.code, info.code == current) { pick(info.code) }
            }
            if (matches.isEmpty()) {
                Text("No currency matches \"$typed\"", style = t.body.copy(color = c.ink3), modifier = Modifier.padding(vertical = 16.dp))
            }
        }
    }
}

@Composable
private fun SheetLabel(text: String) {
    Text(
        text.uppercase(),
        style = EvenlyTheme.text.sectionLabel,
        modifier = Modifier.padding(top = 14.dp, bottom = 2.dp, start = 2.dp),
    )
}

@Composable
private fun CurrencyRow(
    code: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(code, style = t.rowTitle.copy(color = c.ink), modifier = Modifier.width(52.dp))
        Text(
            CurrencyNames.nameOf(code),
            style = t.body.copy(color = c.ink2),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) EvIcon(EvIcons.Check, size = 18.dp, tint = c.blueText)
    }
}

/** Every rate the total used: one row per currency, what it comes to, and the original amount. */
@Composable
internal fun RatesSheet(
    personName: String,
    balance: CombinedBalance,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvSheetScaffold(
        onDismiss = onDismiss,
        title = "Rates used",
        sub = "Each currency is converted to ${balance.target} at today's rate, then added up.",
        dimBackground = true,
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            balance.converted.forEach { part -> RateRow(personName, part, balance.target) }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    owesLabel(personName, balance.totalSubunits < 0),
                    style = t.rowTitle.copy(color = c.ink),
                    modifier = Modifier.weight(1f),
                )
                Text(moneySubunits(abs(balance.totalSubunits), balance.target), style = t.rowValue.copy(fontWeight = FontWeight.ExtraBold))
            }
        }
    }
}

@Composable
private fun RateRow(
    personName: String,
    part: CurrencyPart,
    target: String,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val same = part.currency == target
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(part.currency, style = t.rowTitle.copy(color = c.ink), modifier = Modifier.width(52.dp))
        Text(
            if (same) "No conversion" else rateLabel(part.currency, target, part.rate ?: 1.0),
            style = t.body.copy(color = c.ink2),
            modifier = Modifier.weight(1f),
        )
        Column(horizontalAlignment = Alignment.End) {
            val converted = part.convertedSubunits ?: 0L
            Text(
                (if (converted < 0) "−" else "") + moneySubunits(abs(converted), target),
                style = t.rowValue.copy(color = c.ink, fontWeight = FontWeight.Bold),
            )
            if (!same || part.netSubunits < 0) {
                Text(
                    listOfNotNull(
                        moneySubunits(abs(part.netSubunits), part.currency).takeIf { !same },
                        if (part.netSubunits < 0) "you owe $personName" else "$personName owes you",
                    ).joinToString(" · "),
                    style = t.caption.copy(color = c.ink3),
                )
            }
        }
    }
}
