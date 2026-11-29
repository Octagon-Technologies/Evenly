package app.splitevenly.ui.screen.people

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.SameNameCard
import app.splitevenly.domain.people.SameNameMember
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * "Same person?" on the People list: one name typed by hand in several groups, one row per person it
 * might be. Link and Dismiss write the same rows as the person page's "Same name elsewhere" Link and No.
 */
@Composable
internal fun SameNameCardView(
    card: SameNameCard,
    onDismiss: () -> Unit,
    onLink: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    EvCard(modifier.fillMaxWidth(), padded = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EvAvatar(card.name, size = AvatarSize.Md)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Same ${card.name}?", style = t.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val groups =
                    card.members
                        .flatMap { m -> m.groups.map { it.groupId } }
                        .distinct()
                        .size
                Text(
                    "In $groups of your groups. Link to see them as one person. Only you see this.",
                    style = t.caption.copy(color = c.ink3),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            card.members.forEach { MemberLine(it) }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            EvButton(onClick = onDismiss, variant = ButtonVariant.Secondary, modifier = Modifier.weight(1f)) {
                Text("Dismiss", maxLines = 1)
            }
            EvButton(onClick = onLink, variant = ButtonVariant.Primary, modifier = Modifier.weight(1.6f)) {
                Text("Link these ${card.members.size} people", maxLines = 1, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun MemberLine(m: SameNameMember) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            m.groups.joinToString(", ") { if (it.isQuick) "One-time split" else "${it.emoji}  ${it.name}" },
            style = t.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (m.owedByCurrency.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                "owes ${totalsText(m.owedByCurrency)}",
                style = t.caption.copy(color = c.settled, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
            )
        }
    }
}
