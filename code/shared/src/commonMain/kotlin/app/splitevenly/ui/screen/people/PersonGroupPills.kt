package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.splitevenly.ui.theme.EvenlyTheme

/** One pill on a person's row: a group's emoji and name, or a plain label ("3 expenses") with no emoji. */
internal data class GroupPill(
    val emoji: String?,
    val text: String,
)

/** Pills drawn before the rest fold into "+N others". */
private const val MAX_PILLS = 2

/** "+1 other" / "+3 others": every place a list is cut short says what was left out, by count. */
internal fun othersLabel(n: Int): String = if (n == 1) "+1 other" else "+$n others"

/**
 * A person's groups as pills, as many as fit on one line (at most two), then a "+N others" pill for the rest
 * (owner call 2026-12-18, `design/brainstorm/people-card-groups-and-person-totals.html` option A). Nothing
 * expands: the person page already breaks the amount down by group. If even one pill and the count don't fit,
 * the first pill's name shortens.
 */
@Composable
internal fun GroupPillRow(
    pills: List<GroupPill>,
    modifier: Modifier = Modifier,
) {
    if (pills.isEmpty()) return
    SubcomposeLayout(modifier) { constraints ->
        val gap = 6.dp.roundToPx()
        val loose = Constraints(maxWidth = Constraints.Infinity, maxHeight = constraints.maxHeight)
        val shown = pills.take(MAX_PILLS)
        val measured = shown.mapIndexed { i, p -> subcompose("p$i") { Pill(p) }.first().measure(loose) }
        val countMeasures =
            (pills.size - shown.size..pills.size - 1).filter { it > 0 }.associateWith { hidden ->
                subcompose("c$hidden") { Pill(GroupPill(null, othersLabel(hidden))) }.first().measure(loose)
            }

        fun widthOf(k: Int): Int {
            val hidden = pills.size - k
            val pillsW = measured.take(k).sumOf { it.width } + gap * (k - 1)
            return pillsW + (countMeasures[hidden]?.let { it.width + gap } ?: 0)
        }
        val max = constraints.maxWidth
        val k = (shown.size downTo 1).firstOrNull { widthOf(it) <= max } ?: 1
        val count = countMeasures[pills.size - k]
        val placed: List<Placeable> =
            if (widthOf(k) <= max) {
                measured.take(k)
            } else {
                // Not even one pill fits beside the count: the first pill gives up the width.
                val room = (max - (count?.let { it.width + gap } ?: 0)).coerceAtLeast(0)
                listOf(subcompose("squeezed") { Pill(pills.first()) }.first().measure(loose.copy(maxWidth = room)))
            }
        val all = placed + listOfNotNull(count)
        val height = all.maxOf { it.height }
        val width = (all.sumOf { it.width } + gap * (all.size - 1)).coerceAtMost(max)
        layout(width, height) {
            var x = 0
            all.forEach {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width + gap
            }
        }
    }
}

@Composable
private fun Pill(pill: GroupPill) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val shape = RoundedCornerShape(13.dp)
    Row(
        Modifier
            .heightIn(min = 26.dp)
            .widthIn(min = 26.dp)
            .background(c.surface, shape)
            .border(1.dp, c.border, shape)
            .padding(start = if (pill.emoji != null) 7.dp else 10.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        pill.emoji?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = t.caption)
            Text(" ", style = t.caption)
        }
        Text(
            pill.text,
            style = t.caption.copy(color = c.ink2, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
