package app.splitevenly.ui.screen.group

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.ChipVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvChip
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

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
        Text("They open the link to see and add expenses.", color = c.ink2, fontSize = 13.5.sp)
        Text(
            inviteLink.removePrefix("https://"),
            color = c.ink2,
            fontSize = 12.5.sp,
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
            EvButton("Share link", onClick = onShare, modifier = Modifier.weight(1f), leadingIcon = EvIcons.Share, small = true)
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

private val TipWidth = 248.dp
private val TipMargin = 12.dp
private val TipArrow = 12.dp

/**
 * The one-time tip under the top-bar share button (mock 1A). [anchor] is the bottom centre of that
 * button in the parent's coordinates, and [parentWidthPx] keeps the bubble on screen; the arrow tracks
 * the button wherever the bubble lands. Tapping anywhere on it dismisses it.
 */
@Composable
internal fun ShareTipBubble(
    anchor: Offset,
    parentWidthPx: Int,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val density = LocalDensity.current
    val widthPx = with(density) { TipWidth.toPx() }
    val marginPx = with(density) { TipMargin.toPx() }
    val arrowPx = with(density) { TipArrow.toPx() }
    // Right-lean the bubble so it reads as hanging off the button, then clamp it inside the screen.
    val x = (anchor.x - widthPx + 3 * arrowPx).coerceIn(marginPx, (parentWidthPx - widthPx - marginPx).coerceAtLeast(marginPx))
    val arrowX = (anchor.x - x - arrowPx / 2).coerceIn(arrowPx, widthPx - 2 * arrowPx)
    val bubble = c.ink
    Box(
        Modifier
            .offset { IntOffset(x.roundToInt(), (anchor.y + arrowPx / 4).roundToInt()) }
            .width(TipWidth)
            .clickable(onClick = onDismiss),
    ) {
        Box(
            Modifier
                .offset { IntOffset(arrowX.roundToInt(), 0) }
                .size(TipArrow)
                .rotate(45f)
                .background(bubble),
        )
        Column(
            Modifier
                .padding(top = TipArrow / 2)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bubble)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Invite your friends", color = c.page, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("Share this link. Friends can see and add expenses without the app.", color = c.page, fontSize = 13.sp)
            Text(
                "Got it",
                color = c.blueTint2,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
    }
}
