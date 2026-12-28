package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * Why Back did not leave the bill editor. It sits at the end of a long page, so each refused Back ([attempt])
 * scrolls it into view; off screen, Back just looks broken.
 */
@Composable
internal fun LeaveBillNotice(text: String, attempt: Int, onKeepEditing: () -> Unit, onLeave: () -> Unit) {
    val c = EvenlyTheme.colors
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(attempt) {
        withFrameNanos { } // the notice has no position until its first layout
        requester.bringIntoView()
    }
    Column(
        Modifier
            .bringIntoViewRequester(requester)
            .navigationBarsPadding() // the page scrolls under the home indicator, which would cover the buttons
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(c.warningTint)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, color = c.ink, fontSize = 14.5.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(
                "Keep editing",
                color = c.blueText,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onKeepEditing),
            )
            Text(
                "Leave anyway",
                color = c.ink2,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onLeave),
            )
        }
    }
}
