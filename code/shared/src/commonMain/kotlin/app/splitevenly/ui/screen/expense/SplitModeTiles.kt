package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.clickableClearingFocus
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** Which way the creator is splitting: divide one total, or itemize. Analytics only (split_approach_chosen). */
enum class SplitApproach { Divide, ByItem }

/** One tile under "How to split". [Legacy] stands for a saved Share or Exact split, which new expenses can't pick. */
internal enum class SplitTile { Evenly, Percentage, ByItems, Legacy }

/** The tile a divide mode shows as. Share and Exact are paused for new expenses, so they only appear as [SplitTile.Legacy]. */
internal fun SplitMode.tile(): SplitTile =
    when (this) {
        SplitMode.Even -> SplitTile.Evenly
        SplitMode.Percent -> SplitTile.Percentage
        SplitMode.Share, SplitMode.Exact -> SplitTile.Legacy
    }

/**
 * "How to split": three equal tiles (Evenly, Percentage, By items) right under the amount, so the choice is
 * seen before anyone is picked (`design/brainstorm/unified-add-expense.html`). [legacyMode] adds a fourth
 * tile for an existing Share or Exact expense, so it still opens and edits in its own mode. [showByItems] is
 * false on an edit, because a saved expense can't become an itemized bill in place.
 */
@Composable
internal fun SplitModeTiles(
    selected: SplitTile,
    onSelect: (SplitTile) -> Unit,
    showByItems: Boolean = true,
    legacyMode: SplitMode? = null,
) {
    EvField("How to split") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val tile: @Composable (SplitTile, ImageVector, String) -> Unit = { t, icon, label ->
                ModeTile(Modifier.weight(1f), icon, label, selected == t) { onSelect(t) }
            }
            tile(SplitTile.Evenly, EvIcons.Split, "Evenly")
            tile(SplitTile.Percentage, EvIcons.Percent, "Percentage")
            if (showByItems) tile(SplitTile.ByItems, EvIcons.Food, "By items")
            if (legacyMode != null) {
                tile(SplitTile.Legacy, if (legacyMode == SplitMode.Share) EvIcons.Users else EvIcons.Calculator, legacyMode.tileLabel())
            }
        }
    }
}

private fun SplitMode.tileLabel(): String =
    when (this) {
        SplitMode.Share -> "By share"
        SplitMode.Exact -> "Exact"
        SplitMode.Even -> "Evenly"
        SplitMode.Percent -> "Percentage"
    }

@Composable
private fun ModeTile(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    on: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (on) c.selectionTint else c.page)
            .border(1.5.dp, if (on) c.blue else c.border, shape)
            .semantics {
                role = Role.Tab
                selected = on
            }.clickableClearingFocus(onClick = onClick)
            .padding(vertical = 11.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        EvIcon(icon, size = 20.dp, tint = if (on) c.blueText else c.ink2)
        Text(
            label,
            color = if (on) c.blueText else c.ink2,
            // The tiles share one row, so "Percentage" has to shrink at the phone's largest text sizes.
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 14.5.sp),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}
