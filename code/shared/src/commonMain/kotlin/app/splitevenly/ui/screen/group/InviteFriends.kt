package app.splitevenly.ui.screen.group

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.ChipVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvChip
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.delay

/**
 * The "Invite your friends" card at the top of a group's Expenses tab (mock 1B,
 * `design/brainstorm/feedback-nov-design-calls.html`). The route hides it once someone else has joined.
 * "No app needed" is the chip, not a sentence, because that is the part people need to notice.
 */
@Composable
internal fun InviteFriendsCard(
    inviteLink: String,
    onShare: () -> Unit,
    onCopy: suspend () -> Boolean,
    sharing: Boolean = false,
) {
    val c = EvenlyTheme.colors
    val scope = rememberCoroutineScope()
    var copied by remember(inviteLink) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    val copy: () -> Unit = { scope.launch { copied = onCopy() } }
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)
            .clip(shape)
            .background(c.page)
            .border(1.5.dp, c.blue, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Invite your friends",
                color = c.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            EvChip("No app needed", variant = ChipVariant.Solid)
        }
        Text("They open the link to see and add expenses.", color = c.ink2, fontSize = 14.5.sp)
        Text(
            inviteLink.removePrefix("https://"),
            color = c.ink2,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(10.dp))
                    .clickable { copy() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EvButton(
                "Share link",
                onClick = onShare,
                modifier = Modifier.weight(1f),
                leadingIcon = EvIcons.Share,
                small = true,
                loading = sharing,
            )
            EvButton(
                if (copied) "Copied" else "Copy",
                onClick = copy,
                modifier = Modifier.weight(1f),
                variant = ButtonVariant.Secondary,
                leadingIcon = if (copied) EvIcons.Check else EvIcons.Copy,
                small = true,
            )
        }
    }
}
