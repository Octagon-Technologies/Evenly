package app.splitevenly.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.group.InvitePreview
import app.splitevenly.domain.group.UnclaimedName
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.EvAvatarStack
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSkeleton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.groupIconLabel
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.navigation.JoinState
import app.splitevenly.ui.screen.group.IdentityChecklistPage
import app.splitevenly.ui.screen.group.JoinButton
import app.splitevenly.ui.screen.group.toUi
import app.splitevenly.ui.theme.EvenlyTheme

/** Full-screen destination shared by pasted links and incoming invites. */
@Composable
internal fun JoinGroupSheet(
    state: JoinState,
    onDismiss: () -> Unit,
    onMyGroups: () -> Unit,
    onToggle: (String?) -> Unit,
    onJoin: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val invite = state.preview
    if (invite != null) {
        IdentityChecklistPage(
            names = remember(invite) { invite.candidates.map { it.toUi() } },
            selectedIds = state.picked,
            onToggle = onToggle,
            onBack = onDismiss,
            header = { InviteHeader(invite) },
            newMember = state.newMember,
            onToggleNew = { onToggle(null) },
            error = state.error,
            shake = state.shake,
        ) {
            JoinButton(state.label, state.busy, onJoin)
        }
        return
    }

    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
        EvTopBar(title = "", navIcon = { EvIconButton(EvIcons.Back, onDismiss) }, showDivider = false)
        if (state.expired || state.error != null) {
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                InviteTile { EvIcon(EvIcons.Link, size = 32.dp, tint = c.ink3) }
                Text(
                    if (state.expired) "This link doesn't work" else "Join a group",
                    Modifier.padding(top = 18.dp), color = c.ink, fontSize = 25.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    if (state.expired) "It may be old or not fully copied. Ask someone in the group for a new one." else state.error.orEmpty(),
                    Modifier.widthIn(max = 250.dp).padding(top = 8.dp),
                    color = if (state.expired) c.ink2 else c.danger,
                    fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
                )
            }
            EvButton(
                if (state.expired) "Go to my groups" else "Join",
                if (state.expired) onMyGroups else onJoin,
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        } else {
            InviteSkeleton()
        }
    }
}

@Composable
private fun InviteTile(content: @Composable () -> Unit) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier.size(76.dp).background(c.surface, shape).border(1.dp, c.border, shape),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun InviteHeader(invite: InvitePreview) {
    val c = EvenlyTheme.colors
    val names = remember(invite) { invite.memberNames.map { capitalizeName(it.ifBlank { "Member" }) } }
    Column(Modifier.fillMaxWidth().padding(bottom = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        InviteTile { Text(groupIconLabel(invite.emoji, invite.name), fontSize = 36.sp, color = c.ink) }
        Text(
            invite.name,
            Modifier.padding(top = 12.dp), color = c.ink, fontWeight = FontWeight.Bold, fontSize = 25.sp,
            textAlign = TextAlign.Center, letterSpacing = (-0.5).sp,
        )
        Text(
            if (names.size == 1) "1 person" else "${names.size} people",
            Modifier.padding(top = 4.dp), color = c.ink2, fontSize = 15.sp,
        )
        EvAvatarStack(
            names,
            Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState())
                .semantics { contentDescription = names.joinToString() },
            size = AvatarSize.Md,
            me = { false },
        )
    }
}

@Composable
private fun InviteSkeleton() {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)
            .semantics { contentDescription = "Opening the link" },
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            EvSkeleton(width = 76.dp, height = 76.dp, radius = 24.dp)
            EvSkeleton(Modifier.padding(top = 14.dp), width = 140.dp, height = 24.dp)
            EvSkeleton(Modifier.padding(top = 10.dp), width = 70.dp, height = 15.dp)
            Row(Modifier.padding(top = 16.dp, bottom = 22.dp), horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                repeat(4) { EvSkeleton(width = 36.dp, height = 36.dp, radius = 18.dp) }
            }
        }
        EvSkeleton(width = 190.dp, height = 20.dp)
        Spacer(Modifier.height(6.dp))
        repeat(3) { EvSkeleton(Modifier.padding(top = 8.dp), height = 62.dp, radius = 14.dp) }
    }
}

@Preview
@Composable
private fun JoinPreview() {
    EvenlyTheme {
        val invite = InvitePreview(
            GroupId("group"), "Fall Break", "✈️", listOf("Bob", "Nina", "Steve", "Alex"),
            listOf(
                UnclaimedName(UserId("steve"), "Steve", 2, 6420, "USD", false),
                UnclaimedName(UserId("alex"), "Alex", 1, 1800, "USD", false),
            ),
            alreadyMember = false,
        )
        JoinGroupSheet(JoinState(preview = invite), {}, {}, {}, {})
    }
}
