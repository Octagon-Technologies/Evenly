package app.splitevenly.ui.screen.group

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.screen.expense.WindowOrigin
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * "Back to one-time bills" (make-group-from-bills.md §2.7): above the expenses of a group made from
 * one-time bills, for undoing an accident. It goes for good once the group is used as a group, which the
 * route decides; this only draws it.
 */
@Composable
fun SplitBackRow(
    billCount: Int,
    busy: Boolean,
    error: String?,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.border, shape)
            .clickable(role = Role.Button, enabled = !busy, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (billCount == 1) "Made from 1 one-time bill" else "Made from $billCount one-time bills",
                color = c.ink2,
                fontSize = 14.5.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (busy) "Moving back…" else "Back to one-time bills",
                color = c.blueText,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        error?.let { Text(it, color = c.owe, fontSize = 13.5.sp, modifier = Modifier.padding(top = 6.dp)) }
    }
}

/** Confirms the undo. Nothing is lost, so it is a plain choice rather than a danger sheet. */
@Composable
fun SplitBackSheet(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    Popup(popupPositionProvider = WindowOrigin, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Box(Modifier.fillMaxSize()) {
            EvSheetScaffold(onDismiss = onDismiss, dimBackground = true) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Make these one-time bills again?", color = c.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Each bill goes back to its own card on Home, with its payments. This group goes away.",
                            color = c.ink2,
                            fontSize = 14.5.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 5.dp),
                        )
                    }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EvButton("Back to one-time bills", onConfirm)
                        EvButton("Cancel", onDismiss, variant = ButtonVariant.Dismiss)
                    }
                }
            }
        }
    }
}

@Preview
@Composable
private fun SplitBackRowPreview() {
    EvenlyTheme { SplitBackRow(billCount = 2, busy = false, error = null, onClick = {}) }
}
