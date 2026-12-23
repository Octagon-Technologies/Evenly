package app.splitevenly.ui.screen.expense

import app.splitevenly.domain.people.duplicateNameMessage
import app.splitevenly.domain.people.duplicateNameOf
import app.splitevenly.ui.components.EvNameMatches
import app.splitevenly.ui.components.NameMatchUi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import app.splitevenly.ui.screen.bill.NameEntry
import app.splitevenly.ui.screen.bill.PeopleList
import app.splitevenly.ui.screen.bill.PickerHeader
import app.splitevenly.ui.screen.bill.PickerPersonUi
import app.splitevenly.ui.components.EvSheetScaffold
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.GroupCategory
import app.splitevenly.domain.people.capitalizeName
import app.splitevenly.platform.PickSource
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.EvModalScaffold
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.currencySymbol
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.screen.bill.ScanSourceRow
import app.splitevenly.ui.screen.group.CategoryCatalog
import app.splitevenly.ui.theme.EvenlyTheme

/** The currencies offered in the expense-currency sheet (F2). The group base is seeded separately. */
private val CurrencyChoices = listOf("USD", "EUR", "GBP", "MXN", "CAD", "AUD", "JPY", "INR", "KES")

/** Both pickers select by the ID returned by the local write, including on an existing bill. */
@Composable
internal fun AddParticipantSheet(
    people: List<PickerPersonUi>,
    selected: Set<String>,
    onPick: (String, Boolean) -> Unit,
    onAdd: suspend (String) -> String?,
    onDismiss: () -> Unit,
    payer: Boolean = false,
) {
    val entry = remember { NameEntry() }
    val scope = rememberCoroutineScope()
    val pick by rememberUpdatedState(onPick)
    var closing by remember { mutableStateOf(false) }
    var dismissedDuringAdd by remember { mutableStateOf(false) }

    fun choose(id: String, include: Boolean) {
        pick(id, include)
        if (payer) closing = true
    }

    EvSheetScaffold(
        onDismiss = { if (entry.busy) dismissedDuringAdd = true else onDismiss() },
        dimBackground = true,
        dismissRequested = closing,
    ) {
        if (payer) PickerHeader("Who paid?")
        else PickerHeader("Who's splitting?", onDone = { closing = true }, busy = entry.busy)
        PeopleList(
            entry, people, selected,
            onPick = ::choose,
            onCreate = { name ->
                entry.busy = true
                scope.launch {
                    val id = onAdd(name)
                    entry.busy = false
                    if (id != null) {
                        choose(id, true)
                        if (!payer) entry.picked(id, name)
                    } else {
                        entry.prompt("Couldn't add $name. Try again.")
                    }
                    if (dismissedDuringAdd) onDismiss()
                }
            },
            payer = payer,
            modifier = Modifier.heightIn(max = if (payer) 420.dp else 470.dp),
        )
    }
}

/** Source picker for a locally-attached receipt in the divide flow. */
@Composable
internal fun ReceiptSourceSheet(
    onPick: (PickSource) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    EvModalScaffold(onDismiss = onDismiss) {
        Text("Add a receipt", color = c.ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
        Text(
            "Attach a photo or PDF. It uploads after you save.",
            color = c.ink2,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        ReceiptSourceRow(EvIcons.Image, "Photos") {
            onDismiss()
            onPick(PickSource.Photos)
        }
        ReceiptSourceRow(EvIcons.Archive, "Files (image or PDF)") {
            onDismiss()
            onPick(PickSource.Files)
        }
        ReceiptSourceRow(EvIcons.Camera, "Take a photo") {
            onDismiss()
            onPick(PickSource.Camera)
        }
    }
}

/** Source picker for the itemized body's receipt *scan* (the extracted items pre-fill the list). */
@Composable
internal fun ScanSourceSheet(
    onScan: (PickSource) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    EvModalScaffold(onDismiss = onDismiss) {
        Text("Scan the bill", color = c.ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
        Text(
            "A restaurant check or store receipt with line items. We'll pull them out for you, several pages read as one bill.",
            color = c.ink2,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        ScanSourceRow(EvIcons.Image, "Photos") {
            onDismiss()
            onScan(PickSource.Photos)
        }
        ScanSourceRow(EvIcons.Archive, "Files (image or PDF)") {
            onDismiss()
            onScan(PickSource.Files)
        }
        ScanSourceRow(EvIcons.Camera, "Take a photo") {
            onDismiss()
            onScan(PickSource.Camera)
        }
    }
}

@Composable
internal fun CurrencySheet(
    currency: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    EvModalScaffold(onDismiss = onDismiss) {
        Text("Expense currency", color = c.ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 12.dp))
        CurrencyChoices.forEach { code ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        onPick(code)
                        onDismiss()
                    }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    code,
                    color = c.ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = EvenlyTheme.monoFamily,
                    modifier = Modifier.width(48.dp),
                )
                Text(currencySymbol(code), color = c.ink2, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (code == currency) EvIcon(EvIcons.Check, size = 18.dp, tint = c.blueText)
            }
        }
    }
}

/** Clear is explicit, so reselecting the current category keeps it. */
@Composable
internal fun CategorySheet(
    categories: List<GroupCategory>,
    categoryId: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    fun choose(id: String?) {
        onPick(id)
        onDismiss()
    }
    EvSheetScaffold(onDismiss = onDismiss, dimBackground = true) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Category", Modifier.weight(1f), color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (categoryId != null) {
                Text("Clear", Modifier.clickable { choose(null) }.padding(12.dp), color = c.blueText, fontWeight = FontWeight.SemiBold)
            }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            categories.forEach { category ->
                val selected = category.key == categoryId
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(if (selected) c.blueTint else c.page)
                        .clickable { choose(category.key) }.heightIn(min = 54.dp).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CategoryIcon(category)
                    Text(category.label, Modifier.weight(1f), color = c.ink, fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
                    if (selected) EvIcon(EvIcons.Check, size = 20.dp, tint = c.blueText)
                }
            }
        }
    }
}

@Composable
internal fun PayerSheet(
    participants: List<AddParticipantUi>,
    effectivePayerId: String,
    onPickMember: (String) -> Unit,
    onAddSomeoneNew: suspend (String) -> String?,
    onDismiss: () -> Unit,
) {
    AddParticipantSheet(
        people = participants.map { PickerPersonUi(it.userId, it.name, it.isMe) },
        selected = setOf(effectivePayerId),
        onPick = { id, _ -> onPickMember(id) },
        onAdd = onAddSomeoneNew,
        onDismiss = onDismiss,
        payer = true,
    )
}

/** A tappable source row in the "Add a receipt" sheet (Photos / Files / Camera). */
@Composable
private fun ReceiptSourceRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        EvIcon(icon, size = 20.dp, tint = c.blueText)
        Text(label, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
