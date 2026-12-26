package app.splitevenly.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.billTokenFrom
import app.splitevenly.domain.group.InviteLink
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * Paste-an-invite front door (the manual counterpart to opening an invite link, see [InviteLink]).
 * A real full-screen destination, not a sheet-over-a-blank-page: same shape as [NewGroupSheet]
 * (back arrow in a top bar + scrollable body + pinned footer action) so the two entry points to a
 * group feel identical.
 */
@Composable
fun JoinByLinkSheet(
    onDismiss: () -> Unit = {},
    onSubmit: (token: String) -> Unit = {},
    /** A shared bill link was pasted: it carries a bill token, which the route turns into somewhere to go. */
    onSubmitBill: (token: String) -> Unit = {},
    busy: Boolean = false,
    notice: String? = null,
    onEdit: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var link by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val invite = extractInviteToken(link)
        val bill = billTokenFrom(link)
        when {
            busy -> Unit
            invite != null -> onSubmit(invite)
            bill != null -> onSubmitBill(bill)
            link.isBlank() -> problem = "Paste a link first."
            else -> problem = "That isn't an Evenly link. Copy the whole link and paste it again."
        }
    }
    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding().imePadding()) {
        EvTopBar(title = "Join a friend's group", navIcon = { EvIconButton(EvIcons.Back, onClick = onDismiss) })
        Column(
            Modifier
                .fillMaxSize()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Paste any Evenly link someone shared with you: a group invite or a bill.",
                color = c.ink2,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            )
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                EvField("Link") {
                    EvTextField(
                        link,
                        {
                            link = it
                            problem = null
                            onEdit()
                        },
                        placeholder = "split-evenly.app/…",
                        isError = problem != null,
                        identifier = true,
                    )
                }
                val shown = problem ?: notice
                if (shown != null) Text(shown, color = if (problem != null) c.danger else c.ink2, fontSize = 14.5.sp)
            }
        }
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            EvButton("Continue", { submit() }, loading = busy, leadingIcon = EvIcons.Link)
        }
    }
}

/** The invite token from a pasted link, share message or raw code. */
fun extractInviteToken(raw: String): String? = InviteLink.tokenFrom(raw)

@Preview
@Composable
private fun JoinByLinkPreview() {
    EvenlyTheme { JoinByLinkSheet() }
}
