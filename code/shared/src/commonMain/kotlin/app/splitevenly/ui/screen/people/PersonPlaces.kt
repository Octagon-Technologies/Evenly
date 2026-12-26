package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.theme.EvenlyTheme

/** One place someone is known from: a group, or a one-time bill (which has no group of its own). */
data class PlaceUi(
    val emoji: String,
    val name: String,
    /** Shown after [name] and never truncated: a one-time bill's date. */
    val detail: String? = null,
)

/** Emoji drawn after the lead chip before the rest collapse into "+N". */
private const val MAX_PLACE_EMOJI = 4

/**
 * "from [⛰️ Chicago with Bae] ❤️🎉🏝️": the first place as a chip, every other place as an overlapping emoji.
 * Emoji rather than "+3 more" so the row stays two lines tall and still accounts for every group (owner
 * call 2026-12-01, `design/brainstorm/same-name-and-known-people.html` 2C). [PlacesList] spells them out.
 */
@Composable
fun PlacesSummary(
    lead: String,
    places: List<PlaceUi>,
    modifier: Modifier = Modifier,
) {
    val first = places.firstOrNull() ?: return
    val c = EvenlyTheme.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(lead, color = c.ink2, fontSize = 15.sp, maxLines = 1)
        val chip = RoundedCornerShape(8.dp)
        Row(
            Modifier
                .weight(1f, fill = false)
                .clip(chip)
                .background(c.page)
                .border(1.dp, c.border, chip)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            // The name gives way to the detail: a long name truncates, a date never does.
            Text(
                listOf(first.emoji, first.name).filter { it.isNotBlank() }.joinToString(" "),
                color = c.ink,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            first.detail?.let { Text(" · $it", color = c.ink2, fontSize = 15.sp, maxLines = 1) }
        }
        val rest = places.drop(1)
        if (rest.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp), verticalAlignment = Alignment.CenterVertically) {
                rest.take(MAX_PLACE_EMOJI).forEach { p ->
                    Box(
                        Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(c.surface)
                            .border(1.5.dp, c.page, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Text(p.emoji.ifBlank { p.name.take(1).uppercase() }, fontSize = 11.sp, color = c.ink2) }
                }
            }
            val more = rest.size - MAX_PLACE_EMOJI
            if (more > 0) Text("+$more", color = c.ink3, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** Every place, one per line: what tapping a person opens in place of [PlacesSummary]. */
@Composable
fun PlacesList(
    places: List<PlaceUi>,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        places.forEach { p ->
            Text(
                listOfNotNull(listOf(p.emoji, p.name).filter { it.isNotBlank() }.joinToString("  "), p.detail).joinToString(" · "),
                color = c.ink,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
