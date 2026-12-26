package app.splitevenly.ui.screen.group

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSkeleton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** A join has a roster header and an explicit new-member choice. In-group claims only list names. */
@Composable
internal fun IdentityChecklistPage(
    names: List<UnclaimedNameUi>,
    selectedIds: Set<String>,
    onToggle: (String) -> Unit,
    onBack: () -> Unit,
    groupSubtitle: String? = null,
    header: @Composable (() -> Unit)? = null,
    loading: Boolean = false,
    newMember: Boolean = false,
    onToggleNew: (() -> Unit)? = null,
    error: String? = null,
    shake: Int = 0,
    action: @Composable () -> Unit,
) {
    val c = EvenlyTheme.colors
    val joining = onToggleNew != null
    val offset = remember { Animatable(0f) }
    LaunchedEffect(shake) {
        if (shake > 0) {
            offset.animateTo(0f, keyframes {
                durationMillis = 400
                -7f at 80
                7f at 160
                -7f at 240
                7f at 320
            })
        }
    }
    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
        EvTopBar(
            title = if (joining) "" else "Claim a name",
            subtitle = groupSubtitle,
            navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) },
            showDivider = !joining,
        )
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = if (joining) 4.dp else 16.dp, bottom = 16.dp),
        ) {
            header?.invoke()
            Text(
                "Are any of these you?",
                color = c.ink,
                fontSize = if (joining) 18.sp else 25.sp,
                fontWeight = if (joining) FontWeight.SemiBold else FontWeight.Bold,
                letterSpacing = (-0.4).sp,
            )
            Text(
                if (!loading && !joining && names.isEmpty()) "Nothing left to claim. You've been through every name in this group."
                else "Select all that apply",
                Modifier.padding(top = if (joining) 2.dp else 4.dp, bottom = if (joining) 14.dp else 12.dp),
                color = c.ink2,
                fontSize = if (joining) 15.sp else 16.sp,
            )
            Column(
                Modifier.offset { IntOffset(offset.value.dp.roundToPx(), 0) },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (loading) repeat(2) { EvSkeleton(height = 68.dp, radius = 14.dp) }
                names.forEach { person ->
                    IdentityNameRow(person, selected = person.id in selectedIds, onToggle = { onToggle(person.id) })
                }
                if (onToggleNew != null) IdentityOption("No, I'm new here", newMember, onToggleNew)
            }
        }
        if (joining || names.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().topHairline(c.border).padding(horizontal = 16.dp, vertical = 12.dp)) {
                if (error != null) {
                    Text(
                        error,
                        Modifier.fillMaxWidth().padding(bottom = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = c.danger, fontSize = 14.5.sp, textAlign = TextAlign.Center,
                    )
                }
                action()
            }
        }
    }
}
