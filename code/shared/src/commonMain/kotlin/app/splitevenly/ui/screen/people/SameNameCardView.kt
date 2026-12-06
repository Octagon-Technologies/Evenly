package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.people.SameNameCard
import app.splitevenly.domain.people.SameNameMember
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * "Are these the same Purity?" on the People list: one name typed by hand in several groups, one row per
 * person it might be (`design/brainstorm/same-name-and-known-people.html` 1A). Tapping a row lists every
 * group that person is in. "Different people" and "Same person" write the same rows as the person page's
 * "Same name elsewhere" No and Link.
 */
@Composable
internal fun SameNameCardView(
    card: SameNameCard,
    onDismiss: () -> Unit,
    onLink: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = EvenlyTheme.text
    EvCard(modifier.fillMaxWidth(), padded = true) {
        Text("Are these the same ${capitalizeName(card.name)}?", style = t.rowTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            card.members.forEach { MemberRow(card.name, it) }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            EvButton(onClick = onDismiss, variant = ButtonVariant.Secondary, modifier = Modifier.weight(1f)) {
                Text("Different people", maxLines = 1, textAlign = TextAlign.Center)
            }
            EvButton(onClick = onLink, variant = ButtonVariant.Primary, modifier = Modifier.weight(1f)) {
                Text("Same person", maxLines = 1, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun MemberRow(
    name: String,
    m: SameNameMember,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val places = m.groups.map { PlaceUi(it.emoji, it.name) }
    val expandable = places.size > 1
    var open by remember(m.personKey) { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .then(if (expandable) Modifier.clickable { open = !open } else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        EvAvatar(name, size = AvatarSize.Sm)
        Column(Modifier.weight(1f)) {
            Text(capitalizeName(name), style = t.itemTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (open) {
                PlacesList(places, Modifier.padding(top = 4.dp))
            } else {
                PlacesSummary("in", places, Modifier.padding(top = 4.dp))
            }
        }
        if (m.owedByCurrency.isNotEmpty()) {
            Text(
                "owes ${totalsText(m.owedByCurrency)}",
                style = t.caption.copy(color = c.settled, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
            )
        }
    }
}
