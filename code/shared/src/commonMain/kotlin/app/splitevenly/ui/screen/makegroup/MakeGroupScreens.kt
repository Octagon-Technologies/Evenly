package app.splitevenly.ui.screen.makegroup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSectionLabel
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/** One one-time bill on the pick screen: its title and the other people on it ("Bob, Tom"). */
data class PickBillUi(
    val expenseId: String,
    val title: String,
    val people: String,
)

/**
 * 3.5 · Pick the bills (`design/brainstorm/home-cards-and-make-group.html`). Grouped by how well each bill
 * matches the one the user started from, so the pre-ticks explain themselves. DI-free.
 */
@Composable
fun MakeGroupPickScreen(
    same: List<PickBillUi>,
    some: List<PickBillUi>,
    other: List<PickBillUi>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    hint: String? = null,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding()) {
        EvTopBar(title = "Make a group", navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) })
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text("Ticked bills move into the new group, payments included.", style = t.description)
            BillSection("Same people", same, selected, onToggle)
            BillSection("Some of the same people", some, selected, onToggle)
            BillSection("Other bills", other, selected, onToggle)
        }
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            hint?.let { Text(it, color = c.owe, fontSize = 13.sp) }
            EvButton(
                text =
                    when (selected.size) {
                        0 -> "Next: name the group"
                        1 -> "Next: name the group (1 bill)"
                        else -> "Next: name the group (${selected.size} bills)"
                    },
                // Live with nothing ticked: the route says what is missing on tap (AGENTS.md §7).
                onClick = onNext,
            )
        }
    }
}

@Composable
private fun BillSection(
    title: String,
    bills: List<PickBillUi>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
) {
    if (bills.isEmpty()) return
    Column {
        EvSectionLabel(title)
        EvCard(bordered = true) {
            bills.forEach { b -> BillRow(b, b.expenseId in selected) { onToggle(b.expenseId) } }
        }
    }
}

@Composable
private fun BillRow(
    bill: PickBillUi,
    ticked: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Checkbox, onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .then(if (ticked) Modifier.background(c.blue) else Modifier.border(2.dp, c.border, CircleShape)),
            contentAlignment = Alignment.Center,
        ) {
            if (ticked) EvIcon(EvIcons.Check, size = 14.dp, tint = Color.White)
        }
        Column(Modifier.weight(1f)) {
            Text(
                bill.title,
                color = c.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (bill.people.isNotEmpty()) {
                Text(bill.people, color = c.ink3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A bill moving in, on the name screen. */
data class MovingBillUi(
    val title: String,
    val amount: String,
)

/** 3.6 · Name it and create. One screen, then the user is in the new group. DI-free. */
@Composable
fun MakeGroupNameScreen(
    name: String,
    onNameChange: (String) -> Unit,
    people: String,
    bills: List<MovingBillUi>,
    busy: Boolean,
    error: String?,
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onOpenExisting: (() -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    val t = EvenlyTheme.text
    Column(
        Modifier
            .fillMaxSize()
            .background(c.page)
            .systemBarsPadding()
            .imePadding(),
    ) {
        EvTopBar(title = "Name the group", navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) })
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Group name", style = t.fieldLabel)
                EvTextField(value = name, onValueChange = onNameChange, placeholder = "e.g. Ski trip")
                Text("People: $people", style = t.description)
            }
            Column {
                EvSectionLabel("Moving in")
                EvCard(bordered = true) {
                    bills.forEach { b ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                b.title,
                                color = c.ink,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(b.amount, color = c.ink2, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            Text("Everyone on these bills is added. Links you already shared keep working.", style = t.description)
        }
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            error?.let { Text(it, color = c.owe, fontSize = 13.sp) }
            onOpenExisting?.let { EvButton(text = "Open that group", onClick = it, variant = ButtonVariant.Secondary) }
            EvButton(text = if (busy) "Creating…" else "Create group", onClick = { if (!busy) onCreate() })
        }
    }
}

@Preview
@Composable
private fun MakeGroupPickPreview() {
    EvenlyTheme {
        MakeGroupPickScreen(
            same = listOf(PickBillUi("a", "Pizza night", "Bob, Tom"), PickBillUi("b", "Airport cab", "Bob, Tom")),
            some = listOf(PickBillUi("c", "Movies", "Bob, Tom, Henry")),
            other = listOf(PickBillUi("d", "Coffee", "Amina")),
            selected = setOf("a", "b"),
            onToggle = {},
            onBack = {},
            onNext = {},
        )
    }
}

@Preview
@Composable
private fun MakeGroupNamePreview() {
    EvenlyTheme {
        MakeGroupNameScreen(
            name = "Bob & Tom",
            onNameChange = {},
            people = "you, Bob, Tom",
            bills = listOf(MovingBillUi("Pizza night", "$84.00"), MovingBillUi("Airport cab", "$36.00")),
            busy = false,
            error = null,
            onBack = {},
            onCreate = {},
        )
    }
}
