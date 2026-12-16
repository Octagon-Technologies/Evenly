package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.CombineChoices
import app.splitevenly.domain.people.Person
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.normalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.theme.EvenlyTheme

/** "Who else is Maya?" (`docs/features/combine-people.md`): pick the other name for [person], or yourself. */
@Composable
fun CombineScreen(
    person: Person,
    choices: CombineChoices,
    /** Where someone is, for the line under their name: "Flat bills, Lisbon". */
    placesOf: (Person) -> String,
    onBack: () -> Unit,
    onPick: (Person) -> Unit,
    onPickYou: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val focus = LocalFocusManager.current
    val name = capitalizeName(person.name)
    var query by rememberSaveable { mutableStateOf("") }
    val typed = normalizeName(query)

    fun List<Person>.matching() = filter { p -> typed.isEmpty() || (p.otherNames.map { it.name } + p.name).any { typed in normalizeName(it) } }

    val sections =
        listOf(
            "Same name" to choices.sameName.matching(),
            "Same group" to choices.sameGroup.matching(),
            "Everyone else" to choices.everyoneElse.matching(),
        ).filter { it.second.isNotEmpty() }
    val you = choices.you && (typed.isEmpty() || "you".startsWith(typed) || "me".startsWith(typed))
    val leftOut = choices.withAccounts.matching()

    fun LazyListScope.section(
        label: String,
        people: List<Person>,
    ) {
        item(key = label) {
            Text(label.uppercase(), style = t.sectionLabel.copy(color = c.ink3), modifier = Modifier.padding(top = 6.dp, start = 4.dp))
        }
        items(people, key = { it.key }) { p ->
            EvCard(padded = true, onClick = {
                focus.clearFocus()
                onPick(p)
            }) { CombineRow(p, placesOf(p)) }
        }
    }
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(Modifier.fillMaxSize().background(c.page).imePadding()) {
        StatusBarScrim(c.page)
        EvTopBar(title = "Who else is $name?", navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) }, showDivider = false)
        EvTextField(
            query,
            { query = it },
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            placeholder = "Search names",
            leading = { EvIcon(EvIcons.Search, size = 18.dp, tint = c.ink3) },
        )
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp + bottomInset),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (you) {
                item(key = "you") {
                    EvCard(Modifier.fillMaxWidth(), padded = true, onClick = {
                        focus.clearFocus()
                        onPickYou()
                    }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            EvAvatar("You", size = AvatarSize.Md)
                            Spacer(Modifier.width(12.dp))
                            Text("$name is me", style = t.rowTitle, maxLines = 2)
                        }
                    }
                }
            }
            sections.forEach { (label, people) -> section(label, people) }
            if (!you && sections.isEmpty() && leftOut.isEmpty()) {
                item(key = "none") {
                    Text(
                        if (typed.isEmpty()) "Nobody else is in your groups yet." else "No one called \"${query.trim()}\".",
                        style = t.body.copy(color = c.ink2, textAlign = TextAlign.Center),
                        modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
                    )
                }
            }
            // Named rather than missing, so someone looking for them isn't left guessing.
            if (leftOut.isNotEmpty()) {
                item(key = "accounts") {
                    Text(
                        "Can't be $name, they have their own accounts: ${leftOut.joinToString(", ") { capitalizeName(it.name) }}",
                        style = t.caption.copy(color = c.ink2),
                        modifier = Modifier.padding(top = 10.dp, start = 4.dp, end = 4.dp),
                    )
                }
            }
        }
    }
}

/** One person with where they are and what is owed on balance, in words as well as color. */
@Composable
private fun CombineRow(
    person: Person,
    places: String,
    showAmount: Boolean = true,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(verticalAlignment = Alignment.CenterVertically) {
        EvAvatar(person.name, size = AvatarSize.Md)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(capitalizeName(person.name), style = t.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (places.isNotEmpty()) {
                Text(places, style = t.caption.copy(color = c.ink3), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!showAmount) return@Row
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            listOf("owes you" to person.netTotals, "you owe" to person.netYouOweTotals).forEachIndexed { i, (label, totals) ->
                if (totals.isEmpty()) return@forEachIndexed
                val tint = if (i == 0) c.settled else c.owe
                Text(label, style = t.caption.copy(color = tint))
                totals.entries.sortedByDescending { it.value }.forEach { (cur, v) ->
                    Text(moneySubunits(v, cur), style = t.rowValue.copy(color = tint, fontWeight = FontWeight.Bold))
                }
            }
        }
    }
}

/** What the last step shows before anything is written. */
data class CombineConfirmUi(
    val person: Person,
    /** Null when [person] is the viewer. */
    val other: Person?,
    /** The two as one. Null while it is worked out, and always when [other] is null. */
    val combined: Person?,
    /** Groups where everyone will see the change, null for a one-time bill. Empty when only the viewer does. */
    val sharedGroups: List<String?>,
    /** Bills with both of them on. */
    val billsSplitAgain: Int,
)

@Composable
fun CombineConfirmSheet(
    ui: CombineConfirmUi,
    placesOf: (Person) -> String,
    onCombine: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var closing by remember { mutableStateOf(false) }
    EvSheetScaffold(onDismiss = onDismiss, title = "Finish combining", dimBackground = true, dismissRequested = closing) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EvCard(padded = true) { CombineRow(ui.person, placesOf(ui.person)) }
            if (ui.other != null) {
                EvCard(padded = true) { CombineRow(ui.other, placesOf(ui.other)) }
            } else {
                EvCard(padded = true) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        EvAvatar("You", size = AvatarSize.Md)
                        Spacer(Modifier.width(12.dp))
                        Text("You", style = t.rowTitle)
                    }
                }
            }
            ui.combined?.let { one ->
                Text("SIMPLIFIED", style = t.sectionLabel.copy(color = c.ink3), modifier = Modifier.padding(top = 8.dp, start = 4.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.surface)
                        .padding(16.dp),
                ) {
                    // A bill split again changes what is owed, so no amount is promised until it has been.
                    CombineRow(one, placesOf(one), showAmount = ui.billsSplitAgain == 0)
                }
            }
            Text(
                combineNote(ui),
                style = t.body.copy(color = c.ink2, textAlign = TextAlign.Center),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            EvButton(onClick = onCombine, variant = ButtonVariant.Primary) { Text("Combine") }
            EvButton(onClick = { closing = true }, variant = ButtonVariant.Dismiss) { Text("Cancel") }
            Spacer(Modifier.height(4.dp))
        }
    }
}

internal fun combineNote(ui: CombineConfirmUi): String {
    val name = capitalizeName(ui.person.name)
    val who = if (ui.other == null) "You and $name are" else "They're"
    val split =
        when (ui.billsSplitAgain) {
            0 -> null
            1 -> "$who both on 1 bill, so it will be split again."
            else -> "$who both on ${ui.billsSplitAgain} bills, so those will be split again."
        }
    val groups = ui.sharedGroups
    val where =
        when (groups.size) {
            0 -> return "Only you see this. You can unlink them later."
            1 -> groups[0]?.let { "in $it" } ?: "on the bill"
            else -> "in those groups"
        }
    val between = ui.person.takeIf { ui.other == null && (it.owesYou || it.youOweThem) }?.let { "What you owe each other goes away." }
    return listOfNotNull(split, between, "Everyone $where will see this, and it can't be undone later.").joinToString(" ")
}
