package app.splitevenly.ui.screen.quick

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.expenseDateChipLabel
import app.splitevenly.domain.group.NameSuggestion
import app.splitevenly.domain.group.newPersonNotSameTargets
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.normalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.screen.bill.NameActionRow
import app.splitevenly.ui.screen.bill.NameEntry
import app.splitevenly.ui.screen.bill.PeopleList
import app.splitevenly.ui.screen.bill.PickerPersonUi
import app.splitevenly.ui.theme.EvenlyTheme

private const val MAX_NAME_LENGTH = 40
private const val ME = "you"

/** Keep the identity choice with each name across Back and across unchecking and rechecking it. */
data class QuickName(
    val name: String,
    val sameAs: String? = null,
    val notSameWith: List<String> = emptyList(),
)

@Composable
fun QuickSplitNamesScreen(
    names: List<QuickName>,
    onAdd: (QuickName) -> Unit,
    onRemove: (Int) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    busy: Boolean = false,
    error: String? = null,
    suggestionsFor: (String) -> List<NameSuggestion> = { emptyList() },
    today: String = "",
) {
    val c = EvenlyTheme.colors
    val entry = remember { NameEntry() }
    var unchecked by remember { mutableStateOf(emptyList<QuickName>()) }
    val roster = names + unchecked
    val checked = names.mapTo(mutableSetOf(ME)) { normalizeName(it.name) }
    val people = roster.map { PickerPersonUi(normalizeName(it.name), it.name, false) } + PickerPersonUi(ME, "You", true)
    val query = entry.text.trim()
    fun suggestionsOf(q: String) = suggestionsFor(q).filterNot { s ->
        normalizeName(s.name) == ME || roster.any { it.sameAs == s.userId || normalizeName(it.name) == normalizeName(s.name) }
    }
    val suggestions = suggestionsOf(query)
    val sameName = newPersonNotSameTargets(query, suggestions)

    fun add(person: QuickName): Boolean {
        if (busy || entry.text.isBlank()) return false
        if (names.any { normalizeName(it.name) == normalizeName(person.name) }) {
            entry.prompt("${capitalizeName(person.name)} is already on this bill.")
            return false
        }
        if (person.name.length > MAX_NAME_LENGTH) {
            entry.prompt("Use a name up to $MAX_NAME_LENGTH characters long.")
            return false
        }
        onAdd(person)
        entry.picked(normalizeName(person.name), person.name)
        return true
    }

    fun toggle(id: String, include: Boolean) {
        if (busy || id == ME) return
        entry.error = null
        val index = names.indexOfFirst { normalizeName(it.name) == id }
        if (include && index < 0) {
            val person = unchecked.firstOrNull { normalizeName(it.name) == id } ?: return
            unchecked = unchecked - person
            onAdd(person)
        } else if (!include && index >= 0) {
            unchecked = unchecked + names[index]
            onRemove(index)
        }
    }

    fun submit(name: String): Boolean {
        val key = normalizeName(name)
        if (people.any { it.userId == key }) {
            toggle(key, true)
            entry.picked(key)
            return key != ME
        }
        // Only the suggestion's explicit Add action links a person across two bills.
        // From the submitted name, not the last composition: Return can land before the field recomposes.
        if (newPersonNotSameTargets(name.trim(), suggestionsOf(name.trim())).isNotEmpty()) {
            entry.prompt("Choose the person below, or add a different ${capitalizeName(name)}.")
            return false
        }
        return add(QuickName(name))
    }

    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding().imePadding()) {
        EvTopBar(
            title = "Who's splitting?",
            subtitle = "Split a bill · Step 1 of 2",
            navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) },
        )
        PeopleList(
            entry, people, checked,
            onPick = ::toggle,
            onCreate = { submit(it) },
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 12.dp),
            oneTime = true,
            error = error,
            hasExactSuggestion = sameName.isNotEmpty(),
        ) {
            suggestions.filter { sameName.isEmpty() || it.userId in sameName }.forEach { s ->
                val date = expenseDateChipLabel(s.billDate, today)
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { add(QuickName(s.name, sameAs = s.userId)) }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EvAvatar(s.name, size = AvatarSize.Sm)
                    Column(Modifier.weight(1f)) {
                        Text(capitalizeName(s.name), color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("From ${s.billTitle}, $date", color = c.ink2, fontSize = 14.5.sp)
                    }
                    Text("Add", color = c.blueText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
            }
            if (sameName.isNotEmpty()) {
                NameActionRow("A different ${capitalizeName(query)}") { add(QuickName(query, notSameWith = sameName)) }
            }
        }
        EvButton(
            text = "Next: add the bill · ${names.size + 1}",
            onClick = {
                if (busy) return@EvButton
                val hasOther = names.isNotEmpty()
                val added = query.isNotEmpty() && submit(query)
                when {
                    query.isNotEmpty() && !added && normalizeName(query) != ME -> Unit
                    !hasOther && !added -> entry.prompt("Add at least one person.")
                    else -> onNext()
                }
            },
            modifier = Modifier.fillMaxWidth().topHairline(c.border).padding(horizontal = 16.dp, vertical = 10.dp),
            loading = busy,
        )
    }
}

@Preview
@Composable
private fun QuickSplitNamesPreview() {
    EvenlyTheme {
        QuickSplitNamesScreen(
            names = listOf(QuickName("Ann")),
            onAdd = {},
            onRemove = {},
            onBack = {},
            onNext = {},
            suggestionsFor = { listOf(NameSuggestion("p:s", "s", "Sam", "Dinner at Nopa", "2026-11-12")) },
            today = "2026-11-26",
        )
    }
}
