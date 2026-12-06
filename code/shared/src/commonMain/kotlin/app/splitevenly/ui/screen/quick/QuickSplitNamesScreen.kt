package app.splitevenly.ui.screen.quick

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.splitevenly.domain.expense.expenseDateChipLabel
import app.splitevenly.domain.group.NameSuggestion
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.normalizeName
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvNameMatches
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.NameMatchUi
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.people.PlaceUi
import app.splitevenly.ui.screen.people.PlacesList
import app.splitevenly.ui.screen.people.PlacesSummary
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.flow.first

/** Longest typed-in name we accept; matches what a placeholder row shows without truncating badly. */
private const val MAX_NAME_LENGTH = 40

/**
 * A name on the list, with what the viewer said about who it is (make-group-from-bills.md §2.8): [sameAs] is
 * the earlier placeholder they picked from the suggestions; [notSameWith] are the same-named people shown
 * when they chose "Add new person" instead. Both empty for a name nobody suggested.
 */
data class QuickName(
    val name: String,
    val sameAs: String? = null,
    val notSameWith: List<String> = emptyList(),
)

/**
 * Step 1 of a quick split: just names (mockup 3). Return adds the name and keeps the keyboard up for the
 * next one, and on an empty field closes the keyboard; the creator is always in. Names are all we need, because on the link each person taps
 * their own name and claims it.
 *
 * People come before the bill (the mockup has them second) because the bill step is the full expense
 * editor, which needs the people to show the split, the payer and "By item". DI-free.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val t = EvenlyTheme.text
    var draft by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // Focus only once the push has settled (the entry turns RESUMED). The first focus after launch starts the
    // iOS keyboard, which holds the main thread for about a second; focusing on first composition held back the
    // screen's first frame by that much, so the tap on "Split a one-time bill" looked dead for ~1.5s.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(names.size) {
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        runCatching { focus.requestFocus() }
    }
    // The iOS keyboard keeps its own copy of the text across the clear on return, so the next name arrives
    // as "AnnJoe". Dropping the just-added name from the front of the first keystroke undoes that.
    var lastAdded by remember { mutableStateOf<String?>(null) }

    val picked = names.mapNotNull { it.sameAs }.toSet()
    val suggestions = suggestionsFor(draft).filterNot { it.userId in picked }

    fun add(entry: QuickName): Boolean {
        val name = entry.name.trim()
        if (name.isEmpty()) return false
        if (names.any { normalizeName(it.name) == normalizeName(name) } || normalizeName(name) == "you") {
            hint = "${capitalizeName(name)} is already on the list. Two people can't have the same name, so add a last name or initial."
            return false
        }
        onAdd(entry.copy(name = name.take(MAX_NAME_LENGTH)))
        lastAdded = draft
        draft = ""
        hint = null
        return true
    }

    // Return, the field's Add and Next. When a suggestion has exactly this name, which person is meant is
    // the viewer's call, so nothing is added until they pick a row or "Add new person".
    fun commit(): Boolean {
        val name = draft.trim()
        if (name.isEmpty()) return false
        if (suggestions.any { normalizeName(it.name) == normalizeName(name) }) {
            hint = "Pick $name below, or add a new person."
            return false
        }
        return add(QuickName(name))
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.page)
            .systemBarsPadding()
            .imePadding(),
    ) {
        EvTopBar(
            title = "Who's splitting?",
            subtitle = "Split a bill · Step 1 of 2",
            navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) },
        )
        val scroll = rememberScrollState()
        // With the keyboard up there is room for about one suggestion; bring the rest and "Add new person"
        // into view rather than leaving them under the Next button.
        val suggestionIds = suggestions.map { it.userId }
        LaunchedEffect(suggestionIds) { if (suggestionIds.isNotEmpty()) scroll.animateScrollTo(scroll.maxValue) }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (suggestions.isEmpty()) {
                Text("Type each person's name. They'll tap it on the link to see their share.", style = t.description)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NameChip("You", onRemove = null)
                names.forEachIndexed { i, n -> NameChip(capitalizeName(n.name), onRemove = { onRemove(i) }) }
            }
            EvTextField(
                value = draft,
                onValueChange = {
                    val stale = lastAdded
                    draft =
                        if (draft.isEmpty() && stale != null && it.length > stale.length &&
                            it.startsWith(stale)
                        ) {
                            it.removePrefix(stale)
                        } else {
                            it
                        }
                    lastAdded = null
                    hint = null
                },
                modifier = Modifier.focusRequester(focus),
                placeholder = if (names.isEmpty()) "e.g. Ann" else "Add another name",
                trailing = {
                    Text(
                        "Add",
                        color = c.blueText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(role = Role.Button) { commit() }.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                },
                // Return adds the name and keeps the keyboard up for the next one; on an empty field it closes it.
                onDone = { if (draft.isBlank()) focusManager.clearFocus() else commit() },
            )
            // A name already on this list: the same person (nothing to add) or someone else with that name,
            // who then needs a last name or initial, since the bill can't hold the same name twice.
            EvNameMatches(
                typed = draft,
                people = names.mapIndexed { i, n -> NameMatchUi("list:$i", n.name) },
                caption = "Already on this list",
                pickLabel = "Same person",
                onPick = {
                    hint = "${capitalizeName(it.name)} is already on the list."
                    lastAdded = draft
                    draft = ""
                },
            )
            (hint ?: error)?.let { Text(it, color = c.owe, fontSize = 13.sp) }
            if (suggestions.isNotEmpty()) {
                Column {
                    suggestions.forEach { s ->
                        SuggestionRow(s, dateLabel = { d -> if (today.isEmpty()) d else expenseDateChipLabel(d, today) }) {
                            add(QuickName(s.name, sameAs = s.userId))
                        }
                    }
                }
                // Only when someone listed has exactly this name: that is the one case where "new" is a
                // decision. While a name is half typed, the field's own Add already adds it as typed.
                val typed = draft.trim()
                val sameName = suggestions.filter { normalizeName(it.name) == normalizeName(typed) }.map { it.userId }
                if (sameName.isNotEmpty()) {
                    NewPersonButton(typed) { add(QuickName(typed, notSameWith = sameName)) }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            val count = names.size + 1
            EvButton(
                text =
                    when {
                        count == 1 -> "Next: add the bill"
                        else -> "Next: add the bill · $count people"
                    },
                onClick = {
                    if (busy) return@EvButton
                    val typed = draft.isNotBlank()
                    val added = commit()
                    // Validated on tap, never greyed out (AGENTS.md §7): say what is missing instead. A typed
                    // name that could not be added (already listed, or which Sam?) keeps the user here.
                    when {
                        typed && !added -> Unit
                        names.isEmpty() && !added -> hint = "Add at least one person."
                        else -> onNext()
                    }
                },
                loading = busy,
            )
        }
    }
}

/**
 * One earlier person (§2.8): name, then "from" with their first group as a chip and every other place as an
 * emoji, then Add. Tapping the person (not Add) lists every place instead; with only one place it adds.
 */
@Composable
private fun SuggestionRow(
    s: NameSuggestion,
    dateLabel: (String) -> String,
    onAdd: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val places =
        s.places
            .map { PlaceUi(it.emoji, it.name, it.billDate?.let(dateLabel)) }
            .ifEmpty { listOf(PlaceUi("", s.billTitle, dateLabel(s.billDate))) }
    val expandable = places.size > 1
    var open by remember(s.userId) { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { if (expandable) open = !open else onAdd() }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(c.blueTint2), contentAlignment = Alignment.Center) {
            Text(s.name.take(1).uppercase(), color = c.blueText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(
                capitalizeName(s.name),
                color = c.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (open) {
                PlacesList(places, Modifier.padding(top = 4.dp))
            } else {
                PlacesSummary("from", places, Modifier.padding(top = 4.dp))
            }
        }
        Text(
            "Add",
            color = c.blueText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier =
                Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.blueTint)
                    .clickable(role = Role.Button, onClick = onAdd)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

/** "Add new person named Sam": deliberately a different control from a row's Add. */
@Composable
private fun NewPersonButton(
    name: String,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .padding(top = 6.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.5.dp, c.border, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EvIcon(EvIcons.Plus, size = 16.dp, tint = c.blueText)
        Text(
            "Add new person named \"$name\"",
            color = c.blueText,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun NameChip(
    name: String,
    onRemove: (() -> Unit)?,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .clip(
                shape,
            ).background(c.surface)
            .border(1.dp, c.border, shape)
            .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(c.blueTint2), contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), color = c.blueText, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Text(name, color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        onRemove?.let {
            Box(Modifier.size(22.dp).clip(CircleShape).clickable(role = Role.Button, onClick = it), contentAlignment = Alignment.Center) {
                EvIcon(EvIcons.Close, size = 14.dp, tint = c.ink3)
            }
        }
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
