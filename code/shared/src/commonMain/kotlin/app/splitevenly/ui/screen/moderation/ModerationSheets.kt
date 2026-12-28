package app.splitevenly.ui.screen.moderation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** What you can do about a member (Group settings, screen 3). [blocked] swaps Block for Unblock. */
@Composable
fun MemberActionsSheet(
    name: String,
    blocked: Boolean,
    onReport: () -> Unit,
    onBlock: () -> Unit,
    onUnblock: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val first = firstNameOf(name)
    EvSheetScaffold(onDismiss = onDismiss, dimBackground = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            EvAvatar(name, size = AvatarSize.Lg)
            Text(name, style = EvenlyTheme.text.sheetTitle)
        }
        EvCard(Modifier.padding(top = 16.dp)) {
            MemberAction(EvIcons.Flag, "Report $first", "Tell the Evenly team about a problem", onClick = onReport, first = true)
            if (blocked) {
                MemberAction(EvIcons.Ban, "Unblock $first", "Show what they add again.", onClick = onUnblock)
            } else {
                MemberAction(EvIcons.Ban, "Block $first", "Hide what they add. You both stay in the group.", onClick = onBlock, danger = true)
            }
            MemberAction(EvIcons.UserMinus, "Remove from group", "Their past bills and balances stay.", onClick = onRemove, danger = true)
        }
    }
}

@Composable
private fun MemberAction(
    icon: ImageVector,
    label: String,
    detail: String,
    onClick: () -> Unit,
    danger: Boolean = false,
    first: Boolean = false,
) {
    val c = EvenlyTheme.colors
    val fg = if (danger) c.danger else c.ink
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (first) Modifier else Modifier.topHairline(c.border))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        EvIcon(icon, size = 20.dp, tint = fg)
        Column(Modifier.weight(1f)) {
            Text(label, style = EvenlyTheme.text.itemTitle.copy(color = fg))
            Text(detail, color = c.ink2, fontSize = 14.5.sp)
        }
    }
}

/**
 * The report is in. [queued] means it is saved on this phone and still has to go out, so it can't say "sent".
 * [onBlock] is null when there is nobody to block, or they already are.
 */
@Composable
fun ReportSentSheet(
    personName: String?,
    queued: Boolean,
    onDone: () -> Unit,
    onBlock: (() -> Unit)?,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val first = personName?.let(::firstNameOf) ?: "this person"
    EvSheetScaffold(onDismiss = onDone, dimBackground = true) {
        Box(Modifier.size(52.dp).background(c.settledTint, CircleShape), contentAlignment = Alignment.Center) {
            EvIcon(EvIcons.Check, size = 26.dp, tint = c.settled)
        }
        Text(if (queued) "Report saved" else "Report sent", style = t.sheetTitle, modifier = Modifier.padding(top = 14.dp))
        Text(
            (
                if (queued) {
                    "It sends when Evenly can connect. A person on our team will look at it within 24 hours of that."
                } else {
                    "A person on our team will look at it within 24 hours."
                }
            ) + if (onBlock != null) " You can also block $first, so you stop seeing what they add." else "",
            style = t.description,
            modifier = Modifier.padding(top = 6.dp),
        )
        Column(Modifier.fillMaxWidth().padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EvButton("Done", onDone)
            onBlock?.let { EvButton("Block $first", it, variant = ButtonVariant.Secondary) }
        }
    }
}

/** Says what a block does before it happens (screen 6). [onLeaveGroup] is null where there is no group to leave. */
@Composable
fun BlockPersonSheet(
    personName: String?,
    onBlock: () -> Unit,
    onDismiss: () -> Unit,
    onLeaveGroup: (() -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    val name = personName?.let(::firstNameOf)
    EvSheetScaffold(onDismiss = onDismiss, dimBackground = true) {
        Text("Block ${name ?: "this person"}?", style = EvenlyTheme.text.sheetTitle)
        Column(Modifier.padding(top = 14.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BlockFact(EvIcons.EyeOff, "Photos and bill names they add are hidden from you")
            BlockFact(EvIcons.Bell, "You stop getting notifications about them")
            BlockFact(EvIcons.Receipt, "Bills you share still count, so balances stay right")
            BlockFact(EvIcons.Comment, if (name == null) "They aren't told" else "$name isn't told")
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EvButton("Block ${name ?: "this person"}", onBlock, variant = ButtonVariant.Danger)
            EvButton("Cancel", onDismiss, variant = ButtonVariant.Dismiss)
        }
        onLeaveGroup?.let { leave ->
            Text(
                buildAnnotatedString {
                    append("To stop sharing bills with ${name ?: "them"}, ")
                    withLink(LinkAnnotation.Clickable("leave") { leave() }) {
                        withStyle(SpanStyle(color = c.blueText)) { append("leave the group") }
                    }
                    append(".")
                },
                color = c.ink2,
                fontSize = 14.5.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            )
        }
    }
}

@Composable
private fun BlockFact(
    icon: ImageVector,
    text: String,
) {
    val c = EvenlyTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        EvIcon(icon, size = 20.dp, tint = c.blueText)
        Text(text, color = c.ink, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.weight(1f))
    }
}
