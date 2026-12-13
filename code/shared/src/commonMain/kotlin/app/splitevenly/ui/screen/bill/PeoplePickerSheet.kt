package app.splitevenly.ui.screen.bill

import app.splitevenly.domain.people.normalizeName
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCheck
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.theme.EvenlyTheme

/** Someone the picker can offer: a group member, or a person already on the bill. */
data class PickerPersonUi(
    val userId: String,
    val name: String,
    val isMe: Boolean,
)

/** What a picker visit chose: existing people by id, plus names typed in to be created on Done. */
data class PeoplePick(
    val userIds: Set<String>,
    val newNames: List<String>,
)

private const val NEW_PREFIX = "new:"

/**
 * One sheet for "who's in": the dish total and each person's share up top, then the whole roster with the
 * current selection ticked. One field both finds people and adds new ones: typing filters the roster in
 * place, with an "Add as a new person" row under the matches. Nothing is written until Done, so a person
 * added here and then unticked is never made.
 *
 * Rows are ordered once, on open (ticked first), and never re-sort while the user taps. A typed name that
 * matches someone already listed ticks them instead of creating a duplicate.
 */
@Composable
internal fun PeoplePickerSheet(
    title: String,
    totalSubunits: Long,
    currency: String,
    people: List<PickerPersonUi>,
    initiallySelected: Set<String>,
    sectionLabel: String,
    onDone: (PeoplePick) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val ordered = remember { people.sortedByDescending { it.userId in initiallySelected } }
    var selected by remember { mutableStateOf(initiallySelected) }
    var newNames by remember { mutableStateOf(emptyList<String>()) }
    var typed by remember { mutableStateOf("") }
    var alreadyThere by remember { mutableStateOf<String?>(null) }
    var noneSelected by remember { mutableStateOf(false) }
    var dismissRequested by remember { mutableStateOf(false) }

    fun label(p: PickerPersonUi) = if (p.isMe) "You" else capitalizeName(p.name)

    fun toggle(key: String) {
        selected = if (key in selected) selected - key else selected + key
        noneSelected = false
    }

    fun create() {
        val name = typed.trim()
        if (name.isEmpty()) return
        val existing =
            ordered.firstOrNull {
                normalizeName(label(it)) == normalizeName(name) ||
                    normalizeName(it.name) == normalizeName(name)
            }
        // Same name, any case: never a second person. Tick the one who exists and say so.
        alreadyThere =
            existing?.let {
                if (it.isMe) {
                    "That's you, so you're ticked."
                } else {
                    "${label(it)} is already in this group, so they're ticked. Two people can't have the same name."
                }
            }
        val key =
            if (existing != null) {
                existing.userId
            } else {
                val dup = newNames.firstOrNull { normalizeName(it) == normalizeName(name) }
                if (dup == null) newNames = newNames + name
                NEW_PREFIX + (dup ?: name)
            }
        selected = selected + key
        typed = ""
        noneSelected = false
    }

    // Each ticked person's share, penny-exact. Leftover cents go in the split engine's own order (`allocate`
    // breaks ties by user id, ascending), with not-yet-created people last since their ids are minted later,
    // so a row here shows what that person will actually owe.
    val payOrder =
        ordered.map { it.userId }.filter { it in selected }.sorted() +
            newNames.map { NEW_PREFIX + it }.filter { it in selected }
    val shares = payOrder.zip(evenShares(totalSubunits, payOrder.size)).toMap()
    val n = payOrder.size

    EvSheetScaffold(
        onDismiss = onDismiss,
        title = title,
        dimBackground = true,
        dismissRequested = dismissRequested,
    ) {
        // Folded away only while a name is being typed: with the keyboard up the matches and the "Add as a
        // new person" row need the room, and picking someone or clearing the box brings it straight back.
        if (typed.isBlank()) {
            MoneyStrip(
                totalSubunits = totalSubunits,
                currency = currency,
                count = n,
                uneven = n > 1 && totalSubunits % n != 0L,
                shareSubunits = shares.values.maxOrNull(),
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp, start = 2.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(sectionLabel.uppercase(), style = EvenlyTheme.text.sectionLabel, modifier = Modifier.weight(1f))
            Text(
                if (n == 0) "No one picked" else "$n picked",
                color = c.ink2,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        EvTextField(
            value = typed,
            onValueChange = {
                typed = it
                alreadyThere = null
            },
            placeholder = "Find or add someone",
            leading = { EvIcon(EvIcons.Search, size = 18.dp, tint = c.ink3) },
            minHeight = 46.dp,
            imeAction = ImeAction.Done,
            onDone = { create() },
        )
        alreadyThere?.let { Text(it, color = c.owe, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }

        val key = normalizeName(typed)
        // weight(fill = false): with the keyboard up the list gives up space first, so Done keeps its height.
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .padding(top = 6.dp)
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            if (key.isEmpty()) {
                ordered.forEach { p ->
                    PersonRow(
                        name = label(p),
                        avatarName = p.name,
                        me = p.isMe,
                        note = null,
                        share = shares[p.userId]?.let { moneySubunits(it, currency) },
                        checked = p.userId in selected,
                        onClick = { toggle(p.userId) },
                    )
                }
                newNames.forEach { name ->
                    val k = NEW_PREFIX + name
                    PersonRow(
                        name = name,
                        avatarName = name,
                        me = false,
                        note = "Added when you tap Done",
                        share = shares[k]?.let { moneySubunits(it, currency) },
                        checked = k in selected,
                        onClick = { toggle(k) },
                    )
                }
            } else {
                fun hit(name: String) = normalizeName(name).startsWith(key)
                val found = ordered.filter { hit(it.name) || hit(label(it)) }
                val foundNew = newNames.filter { hit(it) }
                found.forEach { p ->
                    PersonRow(
                        name = label(p),
                        avatarName = p.name,
                        me = p.isMe,
                        highlight = typed.trim().length,
                        note = if (p.isMe) null else "Already in this group",
                        share = shares[p.userId]?.let { moneySubunits(it, currency) },
                        checked = p.userId in selected,
                        onClick = {
                            toggle(p.userId)
                            typed = ""
                        },
                    )
                }
                foundNew.forEach { name ->
                    val k = NEW_PREFIX + name
                    PersonRow(
                        name = name,
                        avatarName = name,
                        me = false,
                        highlight = typed.trim().length,
                        note = "Added when you tap Done",
                        share = shares[k]?.let { moneySubunits(it, currency) },
                        checked = k in selected,
                        onClick = {
                            toggle(k)
                            typed = ""
                        },
                    )
                }
                val exact =
                    found.any { normalizeName(it.name) == key || normalizeName(label(it)) == key } ||
                        foundNew.any { normalizeName(it) == key }
                if (!exact) AddNewRow(typed.trim()) { create() }
            }
        }

        if (noneSelected) {
            Text(
                "Pick at least one person",
                color = c.danger,
                fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
        }
        EvButton(
            "Done",
            {
                if (selected.isEmpty()) {
                    noneSelected = true
                } else {
                    onDone(
                        PeoplePick(
                            userIds = selected.filterNot { it.startsWith(NEW_PREFIX) }.toSet(),
                            newNames = newNames.filter { NEW_PREFIX + it in selected },
                        ),
                    )
                    dismissRequested = true
                }
            },
            modifier = Modifier.padding(top = 12.dp),
            variant = ButtonVariant.Primary,
        )
    }
}

/** [total] split into [parts] slices that sum back exactly; the first `total % parts` get one extra subunit. */
private fun evenShares(
    total: Long,
    parts: Int,
): List<Long> {
    if (parts <= 0) return emptyList()
    val base = total / parts
    val extra = total - base * parts
    return List(parts) { if (it < extra) base + 1 else base }
}

/** The two numbers that matter on this sheet: what the dish cost and what each person pays for it. */
@Composable
private fun MoneyStrip(
    totalSubunits: Long,
    currency: String,
    count: Int,
    uneven: Boolean,
    shareSubunits: Long?,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.blueTint)
            .height(IntrinsicSize.Min)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("Dish total", color = c.ink2, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(moneySubunits(totalSubunits, currency), color = c.ink, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        }
        Box(Modifier.fillMaxHeight().width(1.dp).background(c.blueTint2))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(
                when {
                    count == 1 -> "Pays it all"
                    uneven -> "Each pays about"
                    else -> "Each pays"
                },
                color = c.ink2,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (shareSubunits == null) {
                Text("Pick people", color = c.ink3, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            } else {
                Text(moneySubunits(shareSubunits, currency), color = c.blueText, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
    }
}

/** "Add "kev" as a new person": a different shape from a person row, so it never reads as someone listed. */
@Composable
private fun AddNewRow(
    name: String,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(shape)
            .border(1.5.dp, c.blueTint2, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(c.blueTint), contentAlignment = Alignment.Center) {
            EvIcon(EvIcons.Plus, size = 18.dp, tint = c.blueText)
        }
        Text(
            "Add \"$name\" as a new person",
            color = c.blueText,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = EvenlyTheme.text.sectionLabel,
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp, start = 2.dp),
    )
}

@Composable
private fun PersonRow(
    name: String,
    // The real name, so "You" still shows your initials like the chips on the card do.
    avatarName: String,
    me: Boolean,
    note: String?,
    share: String?,
    checked: Boolean,
    onClick: () -> Unit,
    // How many leading letters of [name] match the search, drawn heavier; 0 for none.
    highlight: Int = 0,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(shape)
            .then(if (checked) Modifier.background(c.blueTint) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        EvAvatar(name = avatarName, me = me, size = AvatarSize.Sm)
        Column(Modifier.weight(1f)) {
            val n = highlight.coerceIn(0, name.length)
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold)) { append(name.take(n)) }
                    append(name.drop(n))
                },
                color = c.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (note != null) Text(note, color = c.ink3, fontSize = 12.sp)
        }
        if (share != null) Text(share, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        EvCheck(checked = checked, onCheckedChange = { onClick() })
    }
}
