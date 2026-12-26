package app.splitevenly.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.theme.EvenlyTheme

/** The Home make-a-group suggestion (3.1): the people other than the viewer, and how many bills. */
data class MakeGroupCardUi(
    val names: List<String>,
    val billCount: Int,
)

/** "Bob, Tom and you" / "Bob and you". */
internal fun withYou(names: List<String>): String =
    when (names.size) {
        0 -> "You"
        1 -> "${names[0]} and you"
        else -> names.joinToString(", ") + " and you"
    }

/** "Bob and Tom" / "Bob, Tom and Ann". */
internal fun andList(names: List<String>): String =
    if (names.size <= 1) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()

/**
 * 3.1 · A strong suggestion at the top of Home when 2+ one-time bills have exactly the same people
 * (`design/brainstorm/home-cards-and-make-group.html`). "Not now" waits for the next such bill; "Don't
 * suggest" ends it for these people (make-group-from-bills.md §2.6).
 */
@Composable
fun MakeGroupSuggestionCard(
    card: MakeGroupCardUi,
    onMakeGroup: () -> Unit,
    onNotNow: () -> Unit,
    onNever: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.5.dp, c.blueText, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row {
            (card.names.take(3).map { it.take(1).uppercase() } + "Y").forEachIndexed { i, initial ->
                Box(
                    Modifier
                        .offset(x = (-8 * i).dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(c.surface)
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(c.blueTint2),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(initial, color = c.blueText, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("${withYou(card.names)} keep splitting", color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                "${card.billCount} one-time bills with the same people. A group keeps one running balance.",
                color = c.ink2,
                fontSize = 14.5.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EvButton("Not now", onNotNow, Modifier.weight(1f), variant = ButtonVariant.Secondary, small = true)
            EvButton("Make a group", onMakeGroup, Modifier.weight(1f), small = true)
        }
        Text(
            "Don't suggest for ${andList(card.names)}",
            color = c.ink3,
            fontSize = 13.5.sp,
            modifier =
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .clickable(role = Role.Button, onClick = onNever)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Preview
@Composable
private fun MakeGroupSuggestionCardPreview() {
    EvenlyTheme { MakeGroupSuggestionCard(MakeGroupCardUi(listOf("Bob", "Tom"), 2), {}, {}, {}) }
}
