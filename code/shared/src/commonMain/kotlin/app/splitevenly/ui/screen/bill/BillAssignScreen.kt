package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.ui.components.BannerVariant
import app.splitevenly.ui.components.EvBanner
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSkeleton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.EvUndoToast
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * Everything the accordion draws. The section lists come from `AssignOrder.layout`, so the screen never
 * decides ordering itself; [resolvedCount] comes from the bill's reconcile, never from chip state.
 */
data class AssignScreenState(
    val title: String,
    val currency: String,
    val totalSubunits: Long,
    val items: List<ClaimItemUi>,
    val completedIds: List<String>,
    val unfinishedIds: List<String>,
    val activeItemId: String?,
    val participants: List<ClaimParticipantUi>,
    val resolvedCount: Int,
    // Group members not on the bill yet: the "Add someone" sheet offers them alongside the bill's people.
    val groupPeople: List<ClaimParticipantUi> = emptyList(),
) {
    val remainingCount: Int get() = items.size - resolvedCount
}

/**
 * "Assign the items" — one open card at a time (frames 5A, 6A, 11). Tapping a header opens that card
 * and closes the last one; the route owns the completion order, so a card just completed under the
 * user's finger stays put until focus moves. The phone holder may assign for anyone, or only their own
 * items and leave the rest. Multi-serving lines open the existing per-serving sheet. DI-free.
 */
@Composable
fun BillAssignScreen(
    state: AssignScreenState,
    onBack: () -> Unit = {},
    onOpenItem: (itemId: String?) -> Unit = {},
    onToggleMember: (itemId: String, userId: String) -> Unit = { _, _ -> },
    onSetServings: (item: ClaimItemUi, pick: ServingsPick) -> Unit = { _, _ -> },
    onTakeOff: (ClaimItemUi, Int) -> Unit = { _, _ -> },
    onRestoreQuantity: (ClaimItemUi) -> Unit = {},
    undoMessage: String? = null,
    onUndo: () -> Unit = {},
    // The "Add someone" sheet's answer for one line: who shares it, including people new to the bill.
    onPickPeople: (itemId: String, pick: PeoplePick) -> Unit = { _, _ -> },
    onReviewEdits: () -> Unit = {},
    onFinish: () -> Unit = {},
    finishing: Boolean = false,
    finishIssues: List<app.splitevenly.domain.expense.UnresolvedLine> = emptyList(),
    onDismissFinishIssues: () -> Unit = {},
    onSaveAndFixLater: () -> Unit = {},
    unseenChangeCount: Int = 0,
    notice: String? = null,
    onDismissNotice: () -> Unit = {},
) {
    val c = EvenlyTheme.colors
    var pickerItemId by remember { mutableStateOf<String?>(null) }
    val byId = state.items.associateBy { it.id }

    val servingsItem = byId[state.activeItemId]?.takeIf { it.opensServings }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page)) {
            StatusBarScrim()
            EvTopBar(
                title = "Assign the items",
                subtitle = "${state.title} · ${state.currency}\u00a0${receiptPrice(state.totalSubunits, state.currency)}",
                navIcon = { EvIconButton(EvIcons.Back, onBack) },
            )
            notice?.let {
                Row(Modifier.fillMaxWidth().clickable { onDismissNotice() }) {
                    EvBanner(it, variant = BannerVariant.Amber, leadingIcon = EvIcons.WifiOff)
                }
            }
            PendingEditsBanner(unseenChangeCount, onReviewEdits)
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                AssignProgressHeader(state.resolvedCount, state.items.size)
            }

            val listState = rememberLazyListState()
            val ordered = state.completedIds + state.unfinishedIds
            LaunchedEffect(state.activeItemId) {
                val id = state.activeItemId ?: return@LaunchedEffect
                val index = ordered.indexOf(id)
                val info = listState.layoutInfo
                val row = info.visibleItemsInfo.firstOrNull { it.key == id }
                if (index >= 0 && (row == null || row.offset < 0 || row.offset + row.size > info.viewportEndOffset)) {
                    listState.animateScrollToItem(index)
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(ordered, key = { it }) { id ->
                    val item = byId[id] ?: return@items
                    AccordionCard(
                        item = item,
                        open = !item.opensServings && id == state.activeItemId,
                        participants = state.participants,
                        currency = state.currency,
                        onHeaderClick = { onOpenItem(if (id == state.activeItemId) null else id) },
                        onToggle = { uid -> onToggleMember(id, uid) },
                        onAddPerson = { pickerItemId = id },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            if (servingsItem == null && undoMessage != null) EvUndoToast(undoMessage, onUndo, Modifier.padding(16.dp))
            Box(Modifier.fillMaxWidth().topHairline(c.border).padding(16.dp)) {
                EvButton("Finish", onFinish, loading = finishing)
            }
        }

        if (finishIssues.isNotEmpty()) {
            FinishRepairSheet(
                finishIssues,
                onDismissFinishIssues,
                onFix = { onDismissFinishIssues(); onOpenItem(it) },
                onSaveAndFixLater,
            )
        }
        servingsItem?.let { item ->
            ServingsSheet(
                item = item,
                participants = state.participants,
                currency = state.currency,
                onSetServings = onSetServings,
                onTakeOff = { index -> onTakeOff(item, index) },
                onRestoreQuantity = { onRestoreQuantity(item) },
                undoMessage = undoMessage,
                onUndo = onUndo,
                notice = notice,
                groupPeople = state.groupPeople,
                onDismiss = { onOpenItem(null) },
            )
        }

        pickerItemId?.let { id -> byId[id] }?.let { item ->
            val onBill = state.participants.map { it.userId }.toSet()
            val people =
                (state.participants + state.groupPeople.filter { it.userId !in onBill })
                    .map { PickerPersonUi(it.userId, it.name, it.isMe) }
            PeoplePickerSheet(
                title = "Who shared ${item.label}?",
                totalSubunits = item.lineTotalSubunits,
                currency = state.currency,
                people = people,
                initiallySelected = item.assignedMemberIds,
                onDone = { pick -> onPickPeople(item.id, pick) },
                onDismiss = { pickerItemId = null },
            )
        }
    }
}

private fun previewItem(
    n: Int,
    label: String,
    qty: Int,
    total: Long,
    rows: List<AssignRowUi>,
    status: ItemStatus,
) = ClaimItemUi("i$n", label, qty, total, rows, status, number = n)

@Preview
@Composable
private fun BillAssignPreview() {
    val you = ClaimParticipantUi("u1", "You", true)
    val purity = ClaimParticipantUi("u2", "Purity", false)
    val items =
        listOf(
            previewItem(
                1,
                "Spicy tuna rolls",
                1,
                1800,
                listOf(AssignRowUi("p", listOf("u1", "u2"), listOf("You", "Purity"), 1, 1800)),
                ItemStatus.RESOLVED,
            ),
            previewItem(2, "Garlic noodles", 1, 1600, listOf(AssignRowUi("p", listOf("u1"), listOf("You"), 1, 1600)), ItemStatus.RESOLVED),
            previewItem(3, "Three lemonades", 3, 1500, emptyList(), ItemStatus.UNCLAIMED),
        )
    EvenlyTheme {
        BillAssignScreen(
            AssignScreenState("Large dinner", "USD", 8600, items, listOf("i1"), listOf("i2", "i3"), "i2", listOf(you, purity), 2),
        )
    }
}

/** The assign route before the bill and its session are ready: the page, the bar, and shaped rows. */
@Composable
fun BillAssignLoading(onBack: () -> Unit) {
    val c = EvenlyTheme.colors
    Column(Modifier.fillMaxSize().background(c.page)) {
        StatusBarScrim()
        EvTopBar(title = "Assign the items", navIcon = { EvIconButton(EvIcons.Back, onBack) }, showDivider = false)
        BillAssignSkeleton()
    }
}

@Composable
internal fun BillAssignSkeleton() {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        EvSkeleton(Modifier.fillMaxWidth(), height = 18.dp)
        repeat(4) { EvSkeleton(Modifier.fillMaxWidth(), height = 52.dp, radius = 13.dp) }
    }
}


@Composable
internal fun FinishRepairSheet(
    issues: List<app.splitevenly.domain.expense.UnresolvedLine>,
    onDismiss: () -> Unit,
    onFix: (String) -> Unit,
    onSaveAndFixLater: () -> Unit,
) {
    val c = EvenlyTheme.colors
    app.splitevenly.ui.components.EvDragSheet(onDismiss) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val first = issues.first()
            Text(
                if (issues.size == 1) "${first.label} is assigned too many times"
                else "${issues.size} items are assigned too many times",
                color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            )
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                issues.forEach { line ->
                    Text("${line.label} has ${line.quantity} ${if (line.quantity == 1) "serving" else "servings"}, but ${line.assignedUnits} are assigned. It isn't in anyone's total yet.", color = c.ink2)
                }
            }
            EvButton("Fix it", { onFix(first.itemId) })
            EvButton("Save and fix later", onSaveAndFixLater, variant = app.splitevenly.ui.components.ButtonVariant.Secondary)
        }
    }
}
