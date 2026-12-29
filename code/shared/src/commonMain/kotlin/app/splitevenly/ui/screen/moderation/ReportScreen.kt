package app.splitevenly.ui.screen.moderation

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.feedback.FeedbackOutcome
import app.splitevenly.domain.feedback.feedbackEditAllowed
import app.splitevenly.domain.moderation.ReportKind
import app.splitevenly.domain.moderation.ReportReason
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvKeyboardDoneBar
import app.splitevenly.ui.components.EvRadio
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.imeAndDoneBarPadding
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** What the report form is about. [personName] is null when this phone doesn't know who added it. */
data class ReportSubjectUi(
    val kind: ReportKind,
    val title: String,
    val personName: String?,
)

/** The report form (docs/features/report-and-block.md, screen 4). A reason is required, the note is not. */
@Composable
fun ReportScreen(
    subject: ReportSubjectUi,
    onBack: () -> Unit,
    onSend: (ReportReason, String) -> Unit,
    sending: Boolean = false,
    failure: FeedbackOutcome? = null,
    /** Bills only: the way out for someone who came here about a wrong amount. */
    onEditBill: (() -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    val focusManager = LocalFocusManager.current
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var note by remember { mutableStateOf("") }
    var showGap by remember { mutableStateOf(false) }
    val first = subject.personName?.let(::firstNameOf)

    // Drawn over the screen it was opened from, so a tap on empty space must stop here.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } }) {
        Column(Modifier.fillMaxSize().background(c.page).navigationBarsPadding()) {
            StatusBarScrim()
            EvTopBar(
                title =
                    when (subject.kind) {
                        ReportKind.Bill -> "Report this bill"
                        ReportKind.Photo -> "Report this photo"
                        ReportKind.Person -> "Report ${first ?: "this person"}"
                    },
                navIcon = { EvIconButton(EvIcons.Back, onBack) },
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .imeAndDoneBarPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                EvCard(Modifier.fillMaxWidth(), fill = true, padded = true) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        EvAvatar(subject.personName ?: "?")
                        Column {
                            Text(subject.title, style = t.itemTitle)
                            if (subject.kind != ReportKind.Person && subject.personName != null) {
                                Text("Added by ${subject.personName}", color = c.ink2, fontSize = 14.5.sp)
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (subject.kind == ReportKind.Person) "What's wrong?" else "What's wrong with it?", style = t.itemTitle)
                    EvCard(Modifier.selectableGroup()) {
                        ReportReason.entries.forEachIndexed { i, option ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .then(if (i > 0) Modifier.topHairline(c.border) else Modifier)
                                    .selectable(selected = reason == option, role = Role.RadioButton) { reason = option }
                                    .heightIn(min = 52.dp)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                EvRadio(selected = reason == option)
                                Text(option.label, color = c.ink, fontSize = 16.sp)
                            }
                        }
                    }
                    if (showGap && reason == null) Text("Pick one.", color = c.danger, fontSize = 14.5.sp)
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        buildAnnotatedString {
                            append("Anything to add? ")
                            withStyle(SpanStyle(color = c.ink2)) { append("Optional") }
                        },
                        style = t.itemTitle,
                    )
                    EvTextField(
                        value = note,
                        onValueChange = { next -> if (feedbackEditAllowed(note, next)) note = next },
                        placeholder = "Tell us what happened",
                        singleLine = false,
                        minHeight = 88.dp,
                    )
                }

                failure?.let { Text(failureText(it), color = c.danger, fontSize = 14.5.sp) }

                EvButton(
                    "Send report",
                    {
                        val picked = reason
                        if (picked == null) {
                            showGap = true
                        } else if (!sending) {
                            onSend(picked, note)
                        }
                    },
                    loading = sending,
                )

                Text(
                    buildAnnotatedString {
                        append("Only the Evenly team sees this.")
                        first?.let { append(" $it won't be told.") }
                        if (subject.kind == ReportKind.Bill && onEditBill != null) {
                            append("\nWrong amount? ")
                            withLink(LinkAnnotation.Clickable("edit") { onEditBill() }) {
                                withStyle(SpanStyle(color = c.blueText)) { append("Edit the bill") }
                            }
                            append(" instead.")
                        }
                    },
                    color = c.ink2,
                    fontSize = 14.5.sp,
                    lineHeight = 21.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        EvKeyboardDoneBar(onDone = { focusManager.clearFocus() }, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

/** "Bob" from "Bob Lin": buttons and sentences use it, headings keep the whole name. */
fun firstNameOf(name: String): String = name.trim().substringBefore(' ').ifBlank { name }

private fun failureText(outcome: FeedbackOutcome): String =
    when (outcome) {
        FeedbackOutcome.NeedsSignIn -> "Your session expired. Sign in again and this sends on its own."
        FeedbackOutcome.RateLimited -> "That's a lot of reports in one hour. Try again a bit later."
        else -> "This couldn't be sent. Try again."
    }

@Preview
@Composable
private fun ReportPreview() {
    EvenlyTheme {
        ReportScreen(ReportSubjectUi(ReportKind.Bill, "Dinner at Kavi", "Bob"), onBack = {}, onSend = { _, _ -> }, onEditBill = {})
    }
}
