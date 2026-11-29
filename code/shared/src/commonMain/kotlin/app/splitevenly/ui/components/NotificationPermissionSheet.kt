package app.splitevenly.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
 * The notification gate's sheet (`design/brainstorm/notification-permission.html`). The explainer exists so
 * the OS's single prompt is only spent on someone who has read what it is for; "Not now" leaves it unspent.
 */
@Composable
fun NotificationPermissionSheet(
    kind: NotificationPromptKind,
    onContinue: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    settingsFailed: Boolean = false,
) {
    PermissionSheetFrame(onDismiss = onDismiss, modifier = modifier) {
        when (kind) {
            NotificationPromptKind.Primer -> PrimerBody()
            NotificationPromptKind.Blocked -> BlockedBody(settingsFailed)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (kind) {
                NotificationPromptKind.Primer -> EvButton("Continue", onContinue)
                NotificationPromptKind.Blocked -> EvButton("Open Settings", onOpenSettings)
            }
            EvButton("Not now", onDismiss, variant = ButtonVariant.Dismiss)
        }
    }
}

@Composable
private fun PrimerBody() {
    val c = EvenlyTheme.colors
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.blueTint), contentAlignment = Alignment.Center) {
        EvIcon(EvIcons.Bell, size = 22.dp, tint = c.blueText)
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("Turn on notifications", color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(
            "Evenly tells you when a friend adds a bill you're on or pays you back.",
            color = c.ink2,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).border(1.dp, c.border, shape).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ExampleNotification("Ann added \"Dinner at Nyama\"")
        ExampleNotification("Joe paid you back")
    }
}

/** A drawing of the banner the user is signing up for; seeing one beats reading about it. */
@Composable
private fun ExampleNotification(body: String) {
    val c = EvenlyTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.surface).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(c.blue), contentAlignment = Alignment.Center) {
            EvIcon(EvIcons.Bell, size = 12.dp, tint = c.onAccent)
        }
        Column {
            Text("Evenly", color = c.ink, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            Text(body, color = c.ink2, fontSize = 11.5.sp)
        }
    }
}

@Composable
private fun BlockedBody(settingsFailed: Boolean) {
    val c = EvenlyTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("Notifications are off for Evenly", color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(
            if (settingsFailed) {
                "Settings didn't open. Find Evenly in your device settings and turn notifications on."
            } else {
                "Your phone only asks once, and it already did. Turn them on in Settings."
            },
            color = c.ink2,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        PermissionStep(1, "Tap Open Settings below")
        PermissionStep(2, "Turn on Allow Notifications")
    }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(c.surface).border(1.dp, c.border, shape).padding(vertical = 4.dp),
    ) {
        Text(
            "EVENLY · NOTIFICATIONS",
            color = c.ink3,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 2.dp),
        )
        SettingsToggleRow(EvIcons.Bell, "Allow Notifications", on = false)
    }
}

@Preview
@Composable
private fun NotificationPermissionSheetPreview() {
    EvenlyTheme { NotificationPermissionSheet(NotificationPromptKind.Primer, {}, {}, {}) }
}
