package app.splitevenly.ui.screen.group

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.UserId
import app.splitevenly.data.claim.ClaimTarget
import app.splitevenly.data.claim.PlaceholderClaimCoordinator
import app.splitevenly.data.claim.joinNames
import app.splitevenly.domain.group.ClaimLine
import app.splitevenly.domain.group.ClaimPreview
import app.splitevenly.domain.group.UnclaimedName
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCheck
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvSpinner
import app.splitevenly.ui.components.formatAmount
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvSelectionTintDark
import app.splitevenly.ui.theme.EvenlyTheme

/** The exact people reviewed, and only the other names actually shown on that checklist. */
data class IdentityAnswer(
    val claim: List<ClaimConfirmPersonUi>,
    val notMe: List<String>,
)

data class ClaimConfirmPersonUi(val id: String, val preview: ClaimPreview) {
    val name: String get() = capitalizeName(preview.name)
}

suspend fun GroupRepository.identityAnswer(
    groupId: GroupId,
    selected: List<UnclaimedNameUi>,
    shown: List<UnclaimedNameUi>,
): IdentityAnswer {
    val picked = selected.map { it.id }.toSet()
    return IdentityAnswer(
        claim = selected.map { ClaimConfirmPersonUi(it.id, claimPreview(groupId, UserId(it.id), it.name)) },
        notMe = shown.map { it.id }.filterNot { it in picked },
    )
}

suspend fun PlaceholderClaimCoordinator.submit(
    groupId: GroupId,
    answer: IdentityAnswer,
    claimer: UserId,
) = answer(
    groupId = groupId,
    claim = answer.claim.map { ClaimTarget(UserId(it.id), it.name) },
    notMe = answer.notMe.map(::UserId),
    claimer = claimer,
)

fun UnclaimedName.toUi(): UnclaimedNameUi =
    UnclaimedNameUi(
        id = userId.value,
        name = capitalizeName(displayName),
        expenseCount = expenseCount,
        amountLabel = currency?.let { moneySubunits(owedSubunits, it) },
    )

internal fun shortEvidence(person: UnclaimedNameUi): String {
    val count = when (person.expenseCount) {
        0 -> return "No expenses yet"
        1 -> "1 expense"
        else -> "${person.expenseCount} expenses"
    }
    return person.amountLabel?.let { "$count · $it owed" } ?: count
}

@Composable
fun IdentityNameRow(
    person: UnclaimedNameUi,
    selected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) = IdentityOption(capitalizeName(person.name), selected, onToggle, modifier, shortEvidence(person))

@Composable
internal fun IdentityOption(
    label: String,
    selected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    evidence: String? = null,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(14.dp)
    val restFill = if (c.isDark) EvSelectionTintDark else c.surface
    val restStroke = if (c.isDark) Color.Transparent else c.border
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) (if (c.isDark) c.blueTint2 else c.blueTint) else restFill)
            .border(1.dp, if (selected) c.blueText.copy(alpha = 0.55f) else restStroke, shape)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        EvCheck(checked = selected)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (evidence != null) Text(evidence, color = c.ink2, fontSize = 14.5.sp)
        }
    }
}

@Composable
fun IdentityChecklistButton(
    selected: List<UnclaimedNameUi>,
    onConfirm: () -> Unit,
    onNoneOfThese: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (selected.size) {
        0 -> EvButton("None of these are me", onNoneOfThese, modifier, variant = ButtonVariant.Tonal)
        1 -> EvButton("Confirm ${capitalizeName(selected.single().name)}", onConfirm, modifier)
        else -> EvButton("Confirm ${selected.size} names", onConfirm, modifier)
    }
}

@Composable
internal fun JoinButton(label: String, busy: Boolean, onClick: () -> Unit) {
    EvButton(onClick = { if (!busy) onClick() }) {
        if (busy) EvSpinner()
        Text(if (busy) "Joining…" else label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One review, always one total row. Paid-for expenses transfer payer history, never debt. */
internal class ClaimCard(val people: List<ClaimConfirmPersonUi>) {
    private val names = joinNames(people.map { it.name })
    val title = "You're $names?"
    val subtitle = if (people.size == 1) "This moves $names's expenses to your account." else "These expenses move to your account."
    val showNames = people.size > 1

    // Even two dollar currencies must remain distinguishable on every line and in the total.
    private val currencies = people.flatMap { it.preview.owed + it.preview.paid }.map { it.currency }.distinct()
    val totals = people.flatMap { it.preview.owed }.groupBy { it.currency }.map { (currency, lines) ->
        money(lines.sumOf { it.amountSubunits }, currency)
    }.ifEmpty { listOf(currencies.singleOrNull()?.let { moneySubunits(0, it) } ?: "Nothing") }

    fun money(amount: Long, currency: String): String =
        if (currencies.size > 1) "$currency ${formatAmount(amount / 100.0)}" else moneySubunits(amount, currency)
}

/** The empty confirmation is only for dismissing names from inside a group. A new join goes straight in. */
@Composable
fun IdentityClaimConfirmSheet(
    people: List<ClaimConfirmPersonUi>,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    noneSub: String = "",
    joining: Boolean = false,
) {
    val c = EvenlyTheme.colors
    val card = remember(people) { people.takeIf { it.isNotEmpty() }?.let(::ClaimCard) }
    EvSheetScaffold(onDismiss = onCancel, dimBackground = true) {
        // Scroll long histories above the last row. The total and both actions stay in view together.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 14.dp)) {
            Text(
                card?.title ?: "None of these are you?",
                color = c.ink, fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp,
            )
            Text(card?.subtitle ?: noneSub, Modifier.padding(top = 6.dp, bottom = 16.dp), color = c.ink2, fontSize = 15.sp)
            if (card != null) ClaimHistory(card)
        }
        if (card != null) ClaimTotal(card.totals)
        JoinButton(if (card == null) "None of these are me" else "Yes, that's me", joining, onConfirm)
        if (!joining) EvButton("Go back", onCancel, Modifier.align(Alignment.CenterHorizontally), variant = ButtonVariant.Text)
    }
}

@Composable
private fun ClaimHistory(card: ClaimCard) {
    val c = EvenlyTheme.colors
    val fill = if (c.isDark) EvSelectionTintDark else c.surface
    Column(
        Modifier.fillMaxWidth().background(fill, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .padding(horizontal = 14.dp, vertical = 2.dp),
    ) {
        card.people.forEachIndexed { index, person ->
            if (card.showNames) {
                Row(
                    Modifier.fillMaxWidth().then(if (index > 0) Modifier.topHairline(c.border) else Modifier)
                        .padding(top = 12.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EvAvatar(person.name, size = AvatarSize.Xs)
                    Text(person.name, color = c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            val preview = person.preview
            if (preview.isEmpty) Text("No expenses yet", Modifier.padding(vertical = 10.dp), color = c.ink2, fontSize = 15.sp)
            (preview.owed + preview.paid).forEachIndexed { i, line ->
                Row(
                    Modifier.fillMaxWidth().then(if (i > 0) Modifier.topHairline(c.border) else Modifier)
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val title = if (i < preview.owed.size) line.title else "Paid for ${line.title}"
                    Text(title, Modifier.weight(1f), color = c.ink, fontSize = 15.sp)
                    Text(
                        card.money(line.amountSubunits, line.currency),
                        color = c.ink, fontSize = 15.sp, fontFamily = EvenlyTheme.monoFamily, fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun ClaimTotal(totals: List<String>) {
    val c = EvenlyTheme.colors
    val fill = if (c.isDark) EvSelectionTintDark else c.surface
    Row(
        Modifier.fillMaxWidth().padding(bottom = 14.dp)
            .background(fill, RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp))
            .padding(horizontal = 14.dp).topHairline(c.borderStrong).padding(vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("You'll owe", Modifier.weight(1f), color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Column(horizontalAlignment = Alignment.End) {
            totals.forEach {
                Text(it, color = c.ink, fontFamily = EvenlyTheme.monoFamily, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Preview
@Composable
private fun IdentityClaimConfirmSheetPreview() {
    EvenlyTheme {
        IdentityClaimConfirmSheet(
            people = listOf(
                ClaimConfirmPersonUi("1", ClaimPreview("Steve", listOf(ClaimLine("Dinner", 4100, "USD"),
                    ClaimLine("Taxi", 2320, "USD")), emptyList(), 6420, "USD")),
                ClaimConfirmPersonUi("2", ClaimPreview("Alex", listOf(ClaimLine("Groceries", 1800, "USD")), emptyList(), 1800, "USD")),
            ),
            onConfirm = {},
            onCancel = {},
        )
    }
}
