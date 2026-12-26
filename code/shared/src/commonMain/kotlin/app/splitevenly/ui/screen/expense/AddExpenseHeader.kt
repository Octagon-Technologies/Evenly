package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.GroupCategory
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.BannerVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvBanner
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvCheck
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.EvParticipantChip
import app.splitevenly.ui.components.EvSelectField
import app.splitevenly.ui.components.clickableClearingFocus
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** Small groups render inline; past this count the list collapses into an expandable row (below). */
private const val PARTICIPANTS_INLINE_THRESHOLD = 6

/** Small rosters stay directly tappable. Larger rosters open the same searchable sheet as Add. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ParticipantsField(
    participants: List<AddParticipantUi>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onAddClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    if (participants.size <= PARTICIPANTS_INLINE_THRESHOLD) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Who's splitting?", color = c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                participants.forEach { p ->
                    val on = p.userId in selected
                    EvParticipantChip(
                        if (p.isMe) "You" else capitalizeName(p.name),
                        selected = on,
                        leading = { EvAvatar(p.name, me = p.isMe, size = AvatarSize.Xs) },
                        trailing = if (on) ({ EvIcon(EvIcons.Check, size = 14.dp) }) else null,
                        onClick = { onToggle(p.userId) },
                    )
                }
                EvParticipantChip(
                    "Add",
                    selected = false,
                    leading = { EvIcon(EvIcons.Plus, size = 15.dp, tint = c.blueText) },
                    onClick = onAddClick,
                )
            }
        }
        return
    }

    EvField("Who's splitting?") {
        EvSelectField(
            "${selected.size} of ${participants.size} selected", onAddClick,
            leading = { EvIcon(EvIcons.Users, size = 18.dp, tint = c.blueText) },
        )
    }
}

/** "Paid by": the payer as a picker row. */
@Composable
internal fun PaidByField(
    name: String,
    isMe: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    EvField("Paid by", modifier = modifier) {
        EvSelectField(name, onClick, leading = { EvAvatar(name, me = isMe, size = AvatarSize.Sm) })
    }
}

/** The editor's top-bar Save. Stays live while incomplete: tapping it reveals the gaps instead of sitting greyed. */
@Composable
internal fun TopBarSaveButton(
    saving: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val active = !saving
    Box(
        Modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (active) c.blue else c.blueTint2)
            .then(if (active) Modifier.clickableClearingFocus(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            if (saving) "Saving…" else "Save",
            color = if (active) c.onAccent else c.disabledInk,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** A refused save's explanation above the editor; tapping it dismisses it. */
@Composable
internal fun EditorNotice(
    notice: String?,
    onDismiss: () -> Unit,
) {
    notice ?: return
    Row(Modifier.fillMaxWidth().clickable { onDismiss() }) {
        EvBanner(notice, variant = BannerVariant.Amber, leadingIcon = EvIcons.Info)
    }
}

/**
 * Who's splitting this, then who paid: the people come first. Testers reached for the payer before adding
 * anyone, so the payer picker misread as "who's in the split". Category (optional) sits beside Paid by;
 * By items skips it (the bill is Food & Drink), so Paid by gets the full row.
 */
@Composable
internal fun PeopleAndPayerRows(
    participants: List<AddParticipantUi>,
    selected: Set<String>,
    onSelected: (Set<String>) -> Unit,
    showErrors: Boolean,
    onAddClick: () -> Unit,
    category: GroupCategory?,
    showCategory: Boolean,
    onCategoryClick: () -> Unit,
    payerName: String,
    payerIsMe: Boolean,
    onPayerClick: () -> Unit,
) {
    ParticipantsField(
        participants = participants,
        selected = selected,
        onToggle = { id -> onSelected(if (id in selected) selected - id else selected + id) },
        onAddClick = onAddClick,
    )
    if (showErrors && selected.isEmpty()) {
        Text("Pick who is splitting this", color = EvenlyTheme.colors.danger, fontSize = 13.5.sp)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = showCategory && (maxWidth < 315.dp * LocalDensity.current.fontScale ||
            (category?.label?.length ?: 0) > 14 || payerName.length > 10)
        if (stack) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CategorySelectField(category, onCategoryClick)
                PaidByField(payerName, isMe = payerIsMe, onClick = onPayerClick)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showCategory) CategorySelectField(category, onCategoryClick, Modifier.weight(1f))
                PaidByField(payerName, isMe = payerIsMe, onClick = onPayerClick, modifier = Modifier.weight(1f))
            }
        }
    }
}
