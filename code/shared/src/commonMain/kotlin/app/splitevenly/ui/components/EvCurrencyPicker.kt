package app.splitevenly.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.fx.CurrencyInfo
import app.splitevenly.domain.fx.splitCommon
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * Centered, searchable currency card shared by Profile, New group and Group settings. The list is
 * height-capped and scrolls inside the card because [EvModalScaffold] already scrolls its own content;
 * search matches code or name.
 *
 * A row only marks the choice; the button applies it. A base currency reaches every new group and total, and
 * when a tap saved at once, a stray one left an account in Armenian Dram (2026-12-29).
 */
@Composable
fun EvCurrencyPickerModal(
    title: String,
    currencies: List<CurrencyInfo>,
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    var choice by remember { mutableStateOf(selected) }
    // Ordered by the saved currency, not [choice], so rows never move under the finger.
    val (common, others) = remember(currencies, selected) { splitCommon(currencies, selected) }
    val matches =
        (common + others).filter { it.code.contains(q, ignoreCase = true) || it.name.contains(q, ignoreCase = true) }
    EvModalScaffold(onDismiss = onDismiss) {
        Text(title, style = t.sheetTitle, modifier = Modifier.padding(bottom = 12.dp))
        EvTextField(
            query,
            { query = it },
            minHeight = 44.dp,
            leading = { EvIcon(EvIcons.Search, size = 18.dp, tint = c.ink3) },
            placeholder = "Search code or name",
        )
        if (matches.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(PickerListHeight), contentAlignment = Alignment.Center) {
                Text("No currencies match “$q”", color = c.ink2, fontSize = 15.sp, textAlign = TextAlign.Center)
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth().height(PickerListHeight).padding(top = 8.dp)) {
                if (q.isEmpty()) {
                    items(common, key = { it.code }) { CurrencyRow(it, it.code == choice) { choice = it.code } }
                    if (others.isNotEmpty()) {
                        item(key = "all") {
                            Text("All currencies", style = t.sectionLabel, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                        }
                    }
                    items(others, key = { it.code }) { CurrencyRow(it, it.code == choice) { choice = it.code } }
                } else {
                    items(matches, key = { it.code }) { CurrencyRow(it, it.code == choice) { choice = it.code } }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EvButton("Cancel", onDismiss, Modifier.weight(1f), variant = ButtonVariant.Dismiss)
            EvButton(if (choice == selected) "Keep $choice" else "Use $choice", { onSelect(choice) }, Modifier.weight(1f))
        }
    }
}

/** Short enough that the buttons stay on screen above the keyboard. */
private val PickerListHeight = 220.dp

@Composable
private fun CurrencyRow(
    info: CurrencyInfo,
    chosen: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = chosen, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(info.code, color = c.ink, fontWeight = FontWeight.SemiBold, fontFamily = EvenlyTheme.monoFamily)
        Text(info.name, color = c.ink2, fontSize = 14.5.sp, modifier = Modifier.weight(1f))
        if (chosen) EvIcon(EvIcons.Check, size = 20.dp, tint = c.blueText)
    }
}
