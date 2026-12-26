package app.splitevenly.ui.screen.bill

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onImeAction
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.normalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvCheck
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

data class PickerPersonUi(val userId: String, val name: String, val isMe: Boolean) {
    val label: String get() = if (isMe) "You" else capitalizeName(name)
}

/** A person's actual name and "You" both find the viewer. An exact match wins over longer prefixes. */
internal fun personMatches(people: List<PickerPersonUi>, query: String): List<PickerPersonUi> {
    val key = normalizeName(query)
    if (key.isEmpty()) return people
    val matches = people.filter { normalizeName(it.name).startsWith(key) || (it.isMe && "you".startsWith(key)) }
    return matches.filter { normalizeName(it.name) == key || (it.isMe && key == "you") }.ifEmpty { matches }
}

/** Entry state lasts one visit. The caller owns IDs, selection and the actual write. */
internal class NameEntry {
    var text by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var focusRequest by mutableIntStateOf(0)
    var shake by mutableIntStateOf(0)
    var fresh by mutableStateOf<String?>(null)
    var added by mutableStateOf(emptyList<PickerPersonUi>())
        private set
    private var lastSubmitted: String? = null

    fun type(value: String) {
        if (busy) return
        // The first iOS keystroke after Return can still contain the previous name.
        val stale = lastSubmitted
        text = if (text.isEmpty() && !stale.isNullOrEmpty() && value.length > stale.length) value.removePrefix(stale) else value
        lastSubmitted = null
        error = null
    }

    fun picked(id: String, newName: String? = null) {
        if (newName != null) added = listOf(PickerPersonUi(id, newName, false)) + added.filterNot { it.userId == id }
        lastSubmitted = text
        text = ""
        error = null
        fresh = id
        focusRequest++
    }

    fun prompt(message: String) {
        error = message
        focusRequest++
        shake++
    }
}

@Composable
internal fun PickerHeader(title: String, onDone: (() -> Unit)? = null, busy: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, Modifier.weight(1f), color = EvenlyTheme.colors.ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (onDone != null) EvButton("Done", onDone, small = true, fillMaxWidth = false, loading = busy)
    }
}

/** A fixed field above a scrolling, locally filtered roster. Picking a search result always includes it. */
@Composable
internal fun PeopleList(
    entry: NameEntry,
    people: List<PickerPersonUi>,
    checked: Set<String>,
    onPick: (String, Boolean) -> Unit,
    onCreate: (String) -> Unit,
    modifier: Modifier = Modifier,
    payer: Boolean = false,
    oneTime: Boolean = false,
    error: String? = null,
    hasExactSuggestion: Boolean = false,
    suggestions: @Composable () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val offset = remember { Animatable(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val query = entry.text.trim()
    val roster = (entry.added + people).distinctBy { it.userId }
    val matches = personMatches(roster, query)
    val exact = matches.firstOrNull {
        query.isNotEmpty() && (normalizeName(it.name) == normalizeName(query) || (it.isMe && query.equals("you", true)))
    }
    LaunchedEffect(entry.focusRequest) {
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        focus.requestFocus()
    }
    LaunchedEffect(query, entry.focusRequest) { scroll.scrollTo(0) }
    LaunchedEffect(entry.shake) {
        if (entry.shake > 0) for (x in listOf(-5f, 5f, -3f, 3f, 0f)) offset.animateTo(x, tween(45))
    }
    LaunchedEffect(entry.fresh, entry.focusRequest) {
        if (entry.fresh != null) {
            delay(850)
            entry.fresh = null
        }
    }

    fun pick(person: PickerPersonUi) {
        if (entry.busy) return
        val id = person.userId
        val include = payer || query.isNotEmpty() || id !in checked
        if (!oneTime || !person.isMe) onPick(id, include)
        if (query.isNotEmpty() && !payer) entry.picked(id)
    }

    fun submit() {
        if (entry.busy) return
        val current = entry.text.trim()
        val currentExact = personMatches((entry.added + people).distinctBy { it.userId }, current)
            .firstOrNull { normalizeName(it.name) == normalizeName(current) || (it.isMe && current.equals("you", true)) }
        when {
            current.isEmpty() -> entry.prompt("Type a name first.")
            currentExact != null -> pick(currentExact)
            else -> onCreate(current)
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        EvTextField(
            entry.text,
            entry::type,
            // Compose exposes no custom return key cap. Give the action its own accessibility label.
            modifier = Modifier.offset(x = offset.value.dp).focusRequester(focus).semantics {
                onImeAction(ImeAction.Done, label = "Add") {
                    submit()
                    true
                }
            },
            placeholder = "Add a name",
            minHeight = 50.dp,
            leading = { EvIcon(EvIcons.Plus, size = 18.dp, tint = c.ink) },
            trailing = {
                if (exact == null) {
                    Text(
                        if (entry.busy) "Adding…" else "Add",
                        modifier = Modifier.clickable(role = Role.Button, onClick = ::submit).padding(vertical = 12.dp, horizontal = 4.dp),
                        color = c.blueText,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            imeAction = ImeAction.Done,
            onDone = ::submit,
        )
        (entry.error ?: error)?.let { Text(it, color = c.danger, fontSize = 14.5.sp) }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            if (exact != null) {
                Text(
                    when {
                        exact.isMe -> "That is you"
                        oneTime -> "${exact.label} is already on this bill"
                        else -> "${exact.label} is already in this group"
                    },
                    Modifier.padding(bottom = 8.dp),
                    color = c.ink2,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            EvCard(Modifier.fillMaxWidth()) {
                matches.forEachIndexed { index, person ->
                    val id = person.userId
                    val on = id in checked
                    val locked = oneTime && person.isMe && query.isEmpty()
                    val background by animateColorAsState(if (entry.fresh == id) c.blueTint2 else c.page)
                    Row(
                        Modifier.fillMaxWidth().background(background)
                            .then(if (index > 0) Modifier.topHairline(c.border) else Modifier)
                            .semantics { selected = on }
                            .then(if (locked) Modifier else Modifier.clickable { pick(person) })
                            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        EvAvatar(person.label, me = person.isMe, size = AvatarSize.Sm)
                        Text(person.label, Modifier.weight(1f), color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        if (entry.added.any { it.userId == id }) {
                            Text("New", Modifier.background(c.blueTint, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                                color = c.blueText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (!payer) EvCheck(checked = on)
                        else if (on) EvIcon(EvIcons.Check, size = 20.dp, tint = c.blueText)
                    }
                }
                if (exact == null) suggestions()
                if (exact != null && !exact.isMe) {
                    NameActionRow("A different ${exact.label}") {
                        entry.error = "Add a last name or initial, so you can tell them apart."
                        entry.focusRequest++
                    }
                } else if (query.isNotEmpty() && exact == null && !hasExactSuggestion && !payer) {
                    NameActionRow("Add \"$query\"", ::submit)
                }
            }
        }
    }
}

@Composable
internal fun NameActionRow(label: String, onClick: () -> Unit) {
    val c = EvenlyTheme.colors
    Row(
        Modifier.fillMaxWidth().topHairline(c.border).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(c.blueTint), contentAlignment = Alignment.Center) {
            EvIcon(EvIcons.Plus, size = 18.dp, tint = c.blueText)
        }
        Text(label, color = c.blueText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** Stands in for someone typed but not saved yet. */
internal fun newPersonId(name: String) = "new:$name"

/** Assignment edits, including new names, remain local until Done. */
data class PeoplePick(val userIds: Set<String>, val newNames: List<String>)

@Composable
internal fun PeoplePickerSheet(
    title: String,
    totalSubunits: Long,
    currency: String,
    people: List<PickerPersonUi>,
    initiallySelected: Set<String>,
    onDone: (PeoplePick) -> Unit,
    onDismiss: () -> Unit,
) {
    val entry = remember { NameEntry() }
    var selected by remember { mutableStateOf(initiallySelected) }
    val initial = remember { initiallySelected }
    val ordered = people.sortedByDescending { it.userId in initial }
    EvSheetScaffold(onDismiss = onDismiss, dimBackground = true) {
        PickerHeader(title, onDone = {
            if (selected.isEmpty()) {
                entry.prompt("Pick at least one person.")
            } else {
                val new = entry.added.filter { it.userId in selected }
                onDone(PeoplePick(selected - new.map { it.userId }.toSet(), new.map { it.name }))
                onDismiss()
            }
        })
        if (entry.text.isBlank()) {
            Text("$currency ${receiptPrice(totalSubunits, currency)}", Modifier.padding(bottom = 10.dp),
                color = EvenlyTheme.colors.ink, fontFamily = EvenlyTheme.monoFamily, maxLines = 1)
        }
        PeopleList(
            entry, ordered, selected,
            onPick = { id, include ->
                selected = if (include) selected + id else selected - id
                entry.error = null
            },
            onCreate = { name ->
                val id = newPersonId(name)
                selected = selected + id
                entry.picked(id, name)
            },
            modifier = Modifier.weight(1f),
        )
    }
}
