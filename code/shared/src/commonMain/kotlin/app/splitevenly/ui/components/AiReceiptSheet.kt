package app.splitevenly.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** Whether the question comes before picking a photo, or about one already added without AI. */
enum class AiReceiptAsk { NewPhoto, AttachedPhoto }

/**
 * The AI question (`design/ai-receipt-consent-mockup.html`). The two answers share one style because a louder
 * Allow would steer a consent choice. [onClosed] fires after the sheet has slid away, null if nobody answered.
 */
@Composable
internal fun AiReceiptSheet(
    ask: AiReceiptAsk,
    onPrivacy: () -> Unit,
    onClosed: (Boolean?) -> Unit,
) {
    val c = EvenlyTheme.colors
    var answer by remember { mutableStateOf<Boolean?>(null) }
    EvSheetScaffold(onDismiss = { onClosed(answer) }, dimBackground = true, dismissRequested = answer != null) {
        Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Read receipts with AI?", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "To fill in the bill for you, Evenly sends your receipts to Claude AI.",
                color = c.ink2,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            )
            Row(
                Modifier.padding(top = 4.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EvIcon(EvIcons.Lock, size = 20.dp, tint = c.blueText)
                Text("It isn't used to train AI", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EvButton("Allow", { if (answer == null) answer = true }, variant = ButtonVariant.Secondary)
            EvButton(
                if (ask == AiReceiptAsk.NewPhoto) "Add photo without AI" else "Keep photo without AI",
                { if (answer == null) answer = false },
                variant = ButtonVariant.Secondary,
            )
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("You can change this anytime in Settings.", color = c.ink2, fontSize = 13.5.sp, textAlign = TextAlign.Center)
            Text(
                "Privacy policy",
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onPrivacy).padding(horizontal = 12.dp, vertical = 8.dp),
                color = c.blueText,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
