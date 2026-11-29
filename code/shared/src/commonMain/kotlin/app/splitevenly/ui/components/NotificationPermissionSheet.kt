package app.splitevenly.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** Which half of the notification gate to show: the explainer before the OS prompt, or the way back after a refusal. */
enum class NotificationPromptKind { Primer, Blocked }

/**
 * The notification gate's sheet (`design/brainstorm/notification-permission-v2.html`), on the app's standard
 * sheet so it reads like every other one. The explainer exists so the OS's single prompt is only spent on
 * someone who has read what it is for; "Not now" leaves it unspent.
 */
@Composable
fun NotificationPermissionSheet(
    kind: NotificationPromptKind,
    onContinue: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    // Set when the OS refused to open its own settings screen: the steps switch to the manual route.
    settingsFailed: Boolean = false,
) {
    val blocked = kind == NotificationPromptKind.Blocked
    // "Not now" closes through the sheet's own slide-out, the same exit as a swipe or an outside tap.
    var closing by remember { mutableStateOf(false) }
    EvSheetScaffold(
        onDismiss = onDismiss,
        modifier = modifier,
        dismissRequested = closing,
        title = if (blocked) "Notifications are off" else "Turn on notifications",
        sub =
            when {
                !blocked -> "Receive notifications when"
                settingsFailed -> "Settings didn't open. Open your phone's Settings app yourself."
                else -> "You can turn them on in Settings."
            },
    ) {
        EvCard(fill = true) {
            if (blocked) {
                SheetRow(first = true, lead = { NumberTile(1) }, title = if (settingsFailed) "Find Evenly in Settings" else "Tap Open Settings")
                // The switch they are about to look for, drawn off. Tapping it goes where it points rather
                // than doing nothing.
                SheetRow(first = false, lead = { NumberTile(2) }, title = "Turn on Allow Notifications") {
                    EvToggle(checked = false, onCheckedChange = { onOpenSettings() })
                }
            } else {
                // The same two events as the switches behind the sheet, so it says exactly what is turning on.
                SheetRow(first = true, lead = { IconTile(EvIcons.Receipt) }, title = "A friend adds a bill you're on")
                SheetRow(first = false, lead = { IconTile(EvIcons.Wallet) }, title = "Someone pays you back")
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (blocked) EvButton("Open Settings", onOpenSettings) else EvButton("Continue", onContinue)
            EvButton("Not now", { closing = true }, variant = ButtonVariant.Dismiss)
        }
    }
}

/** One row of the sheet's card: a leading tile, a bold line, an optional trailing control; hairline inset past the tile. */
@Composable
private fun SheetRow(
    first: Boolean,
    lead: @Composable () -> Unit,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.padding(vertical = 12.dp)) { lead() }
        Row(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .then(if (first) Modifier else Modifier.topHairline(c.border))
                .padding(end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = c.ink)
            trailing?.invoke()
        }
    }
}

@Composable
private fun IconTile(icon: ImageVector) {
    val c = EvenlyTheme.colors
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(c.page), contentAlignment = Alignment.Center) {
        EvIcon(icon, size = 20.dp, tint = c.ink2)
    }
}

@Composable
private fun NumberTile(number: Int) {
    val c = EvenlyTheme.colors
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(c.blueTint), contentAlignment = Alignment.Center) {
        Text("$number", color = c.blueText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Preview
@Composable
private fun NotificationPermissionSheetPreview() {
    EvenlyTheme { NotificationPermissionSheet(NotificationPromptKind.Primer, {}, {}, {}) }
}
