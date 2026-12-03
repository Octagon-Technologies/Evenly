package app.splitevenly.ui.screen.people

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.delay

/** What the filter calls [option]: "All groups", "One-time", or the group's name. */
fun scopeLabel(option: ScopeOption): String =
    when (option.scope) {
        PeopleScope.All -> "All groups"
        PeopleScope.OneTime -> "One-time"
        is PeopleScope.Group -> option.name
    }

/**
 * The People group filter (`design/brainstorm/unified-balances.html`, D13): one full-width rounded bar with a
 * dropdown button. Tapping it opens every option under the bar; the current one sits on 70% blue, the one
 * tapped turns full blue for a beat so the choice registers, then the list closes and [onSelect] runs.
 */
@Composable
fun PeopleScopeBar(
    options: List<ScopeOption>,
    selected: PeopleScope,
    onSelect: (PeopleScope) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    var open by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<PeopleScope?>(null) }
    var barWidthPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val current = options.firstOrNull { it.scope == selected } ?: ScopeOption(selected)
    val chevron by animateFloatAsState(if (open) 180f else 0f)
    LaunchedEffect(picked) {
        val choice = picked ?: return@LaunchedEffect
        delay(PICK_BEAT_MS)
        // [picked] stays set through the close, so the tapped row is still the blue one while the list fades.
        onSelect(choice)
        open = false
    }
    Box(modifier.fillMaxWidth()) {
        val shape = RoundedCornerShape(99.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .onSizeChanged { barWidthPx = it.width }
                .clip(shape)
                .background(c.surface)
                .border(1.dp, if (open) c.blueText else c.border, shape)
                .clickable(onClickLabel = "Choose a group") {
                    picked = null
                    open = !open
                }.padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (current.emoji.isNotEmpty()) {
                Text(current.emoji, style = t.body)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                scopeLabel(current),
                style = t.rowTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.size(32.dp).background(c.blueTint, CircleShape), contentAlignment = Alignment.Center) {
                EvIcon(EvIcons.ChevD, size = 16.dp, tint = c.blueText, modifier = Modifier.rotate(chevron))
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            offset = DpOffset(0.dp, 6.dp),
            shape = RoundedCornerShape(18.dp),
            containerColor = c.surface,
            modifier = Modifier.width(with(density) { barWidthPx.toDp() }),
        ) {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEach { option ->
                    val isPicked = option.scope == picked
                    val isCurrent = picked == null && option.scope == selected
                    val fill =
                        when {
                            isPicked -> c.blue
                            isCurrent -> c.blue.copy(alpha = 0.7f)
                            else -> c.surface
                        }
                    val onFill = isPicked || isCurrent
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(fill)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                if (picked == null) picked = option.scope
                            }.padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(option.emoji, style = t.body, modifier = Modifier.width(26.dp))
                        Text(
                            scopeLabel(option),
                            style =
                                t.body.copy(
                                    color = if (onFill) c.onAccent else c.ink,
                                    fontWeight = if (onFill) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** How long the tapped option shows full blue before the list closes. */
private const val PICK_BEAT_MS = 180L
