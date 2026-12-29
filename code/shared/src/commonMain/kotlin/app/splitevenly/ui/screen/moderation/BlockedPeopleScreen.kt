package app.splitevenly.ui.screen.moderation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvEmptyState
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

data class BlockedPersonUi(
    val userId: String,
    val name: String,
    val dateLabel: String,
)

/** Settings > Privacy > Blocked people (screen 8). [people] is null until the list has loaded. */
@Composable
fun BlockedPeopleScreen(
    people: List<BlockedPersonUi>?,
    onUnblock: (String) -> Unit,
    onBack: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(Modifier.fillMaxSize().background(c.page).navigationBarsPadding()) {
        StatusBarScrim()
        EvTopBar("Blocked people", navIcon = { EvIconButton(EvIcons.Back, onBack) })
        when {
            people == null -> {}

            people.isEmpty() -> {
                EvEmptyState(
                    title = "Nobody blocked",
                    text = "To block someone, tap their name in Group settings, or tap ••• on a bill they added.",
                    icon = EvIcons.Ban,
                )
            }

            else -> {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    EvCard {
                        people.forEachIndexed { i, p ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .then(if (i > 0) Modifier.topHairline(c.border) else Modifier)
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                EvAvatar(p.name)
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, style = t.itemTitle)
                                    Text("Blocked ${p.dateLabel}", color = c.ink2, fontSize = 14.5.sp)
                                }
                                EvButton(
                                    "Unblock",
                                    { onUnblock(p.userId) },
                                    variant = ButtonVariant.Secondary,
                                    small = true,
                                    fillMaxWidth = false,
                                )
                            }
                        }
                    }
                    Text(
                        "You don't see photos or bill names from people here. Bills you share with them still count.",
                        color = c.ink2,
                        fontSize = 14.5.sp,
                        lineHeight = 21.sp,
                    )
                }
            }
        }
    }
}

@Preview
@Composable
private fun BlockedPeoplePreview() {
    EvenlyTheme { BlockedPeopleScreen(listOf(BlockedPersonUi("u", "Bob Lin", "Dec 28")), {}, {}) }
}
