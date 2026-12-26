package app.splitevenly.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.people.normalizeName
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** Someone already in the group (or already on the list) whose name a typed name could mean. */
data class NameMatchUi(
    val userId: String,
    val name: String,
)

/** People whose name starts with what is typed, exact matches first. Empty until something is typed. */
fun matchingNames(
    typed: String,
    people: List<NameMatchUi>,
    limit: Int = 4,
): List<NameMatchUi> {
    val key = normalizeName(typed)
    if (key.isEmpty()) return emptyList()
    return people
        .filter { normalizeName(it.name).startsWith(key) }
        .sortedBy { if (normalizeName(it.name) == key) 0 else 1 }
        .take(limit)
}

/**
 * The "is this who you mean?" list under a name field (the same rows as the one-time names screen's
 * suggestions): everyone already here whose name starts with what is typed, each with a [pickLabel] action.
 * When the typed name is exactly someone's, "Someone else named X" (shown when [allowDifferentPerson]) swaps
 * itself for a prompt to add a last name or initial, since one group can't hold the same name twice. The
 * field is never rewritten here: the iOS keyboard writes its own copy of the text back and would undo it.
 *
 * [caption] says where each match is ("In this group", "On this list"). Draws nothing with no matches.
 */
@Composable
fun EvNameMatches(
    typed: String,
    people: List<NameMatchUi>,
    caption: String,
    pickLabel: String,
    onPick: (NameMatchUi) -> Unit,
    allowDifferentPerson: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // The exact name someone said is a different person; cleared by typing anything else.
    var askedFor by remember { mutableStateOf<String?>(null) }
    val matches = matchingNames(typed, people)
    if (matches.isEmpty()) return
    val c = EvenlyTheme.colors
    val key = normalizeName(typed)
    val exact = matches.any { normalizeName(it.name) == key }
    Column(modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(caption, color = c.ink3, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
        matches.forEach { m ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onPick(m) }
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(c.blueTint2), contentAlignment = Alignment.Center) {
                    Text(
                        m.name
                            .trim()
                            .take(1)
                            .uppercase(),
                        color = c.blueText,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    capitalizeName(m.name),
                    color = c.ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    pickLabel,
                    color = c.blueText,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(c.blueTint)
                            .clickable(role = Role.Button) { onPick(m) }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
        if (exact && allowDifferentPerson && askedFor == key) {
            Text(
                "Add a last name or initial to tell them apart, like ${capitalizeName(
                    typed.trim(),
                )} ${capitalizeName(typed.trim()).take(1)}.",
                color = c.owe,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp),
            )
        } else if (exact && allowDifferentPerson) {
            val name = capitalizeName(typed.trim())
            val shape = RoundedCornerShape(12.dp)
            Row(
                Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .clip(shape)
                    .background(c.surface)
                    .border(1.5.dp, c.border, shape)
                    .clickable(role = Role.Button) { askedFor = key }
                    .padding(vertical = 12.dp, horizontal = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EvIcon(EvIcons.Plus, size = 16.dp, tint = c.blueText)
                Text(
                    "Someone else named $name",
                    color = c.blueText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}
