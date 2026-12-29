package app.splitevenly.ui.screen.group

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.expense.ExpenseCategory
import app.splitevenly.platform.isIOS
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.ChipVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvBanner
import app.splitevenly.ui.components.EvChip
import app.splitevenly.ui.components.EvContextMenu
import app.splitevenly.ui.components.EvDot
import app.splitevenly.ui.components.EvEmptyState
import app.splitevenly.ui.components.EvFab
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvMenuAction
import app.splitevenly.ui.components.EvSegmented
import app.splitevenly.ui.components.EvToast
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.EvUndoToast
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.expense.DELETE_BILL_BODY
import app.splitevenly.ui.screen.expense.DeleteBillSheet
import app.splitevenly.ui.screen.people.KnownPersonUi
import app.splitevenly.ui.screen.settings.MemberRowUi
import app.splitevenly.ui.theme.EvenlyTheme
import app.splitevenly.ui.theme.categoryColor

data class ExpenseItemUi(
    val id: String,
    val title: String,
    val sub: String,
    val icon: ImageVector,
    val remaining: Double,
    val original: Double,
    val settled: Boolean = false,
    val unread: Boolean = false,
    val currencySymbol: String = "$",
    // Richer-card fields (F-polish): payer attribution, category accent, and the viewer's own stake.
    val payerName: String = "",
    val payerIsMe: Boolean = false,
    val amountLabel: String = "",
    val categoryColor: Color? = null,
    val stakeLabel: String? = null,
    val stakeAmount: String? = null,
    val stakeOwedToYou: Boolean = false,
    /** The viewer paid for it or has a share in it; drawn as the left-edge strip, never explained in copy. */
    val involved: Boolean = false,
    /** Split by items: its long-press edit opens the bill editor, not the amount editor. */
    val itemized: Boolean = false,
    /** The real name behind "Hidden bill", for its "Show name"; null when nothing is hidden. */
    val hiddenTitle: String? = null,
)

/** What an expense row does on tap and from its long-press menu. */
class ExpenseRowActions(
    val onOpen: (String) -> Unit,
    val onEdit: (ExpenseItemUi) -> Unit,
    val onDelete: (String) -> Unit,
)

data class ExpenseDayUi(
    val label: String,
    val items: List<ExpenseItemUi>,
)

enum class ExpensesState { Loading, Failed, Empty, Populated }

/** Shared corner radius for the expense feed's per-row cards (and the settled tray). */
private val ExpenseCardShape = RoundedCornerShape(14.dp)

/** 3dp, not 2dp: 2dp went faint against the black dark-mode page (design/web-group-page-mockup.html). */
private val InvolvedStripWidth = 3.dp

/**
 * Whether [inviteLink] is a real join link rather than the "Generating link…" placeholder.
 *
 * Keyed on the path segment, deliberately **not** the host: the host is branding and has already
 * changed once (sharecost.app to split-evenly.app), and may change again if the domain moves. The
 * previous version of this test matched the brand prefix, and the rebrand silently falsified it,
 * so the invite QR stopped rendering with nothing to catch it.
 */
internal fun hasInviteToken(inviteLink: String): Boolean = "/j/" in inviteLink

/** 6 · Group · Expenses tab (design/src/screens-group.jsx). Hosted inside GroupHomeScreen. */
@Composable
fun GroupExpensesTab(
    groupEmoji: String = "🏝️",
    groupName: String = "Tulum Trip",
    state: ExpensesState = ExpensesState.Populated,
    onRetry: () -> Unit = {},
    days: List<ExpenseDayUi> = GroupSamples.days,
    drafts: Int = 1,
    offline: Boolean = false,
    filterActive: Boolean = false,
    inviteLink: String = "https://split-evenly.app/j/8Kk2-Tulum",
    onBack: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onAdd: () -> Unit = {},
    onOpenExpense: (String) -> Unit = {},
    onEditExpense: (ExpenseItemUi) -> Unit = {},
    onDeleteExpense: (String) -> Unit = {},
    onSearch: () -> Unit = {},
    onFilter: () -> Unit = {},
    onClearFilter: () -> Unit = {},
    onOpenDrafts: () -> Unit = {},
    onCopyInvite: suspend () -> Boolean = { false },
    onShareInvite: () -> Unit = {},
    // True from a share tap until the OS share sheet is up; the Members sheet's share row shows progress.
    sharingInvite: Boolean = false,
    // The roster for the members strip (T2). Empty until the members load, which hides the strip.
    members: List<MemberRowUi> = emptyList(),
    onAddMember: suspend (name: String) -> String? = { null },
    // "People you know" (docs/features/people-tab.md): someone from your other groups, added and linked.
    knownPeople: List<KnownPersonUi> = emptyList(),
    onAddKnown: suspend (KnownPersonUi) -> String? = { null },
    unresolvedBills: List<UnresolvedBillUi> = emptyList(),
    onOpenBill: (String) -> Unit = {},
    overpaid: List<OverpaidUi> = emptyList(),
    onPayBack: (OverpaidUi) -> Unit = {},
    // "Is this you?" (identity claim). Rendered here because this is where people actually look; the
    // settings row and the full-screen list are the deliberate second and third doors, not the first.
    identityNames: List<UnclaimedNameUi> = emptyList(),
    identityFinished: Boolean = false,
    onIdentityConfirm: (selected: List<UnclaimedNameUi>, shown: List<UnclaimedNameUi>) -> Unit = { _, _ -> },
    onIdentityNoneOfThese: (shown: List<UnclaimedNameUi>) -> Unit = {},
    onIdentitySeeAll: () -> Unit = {},
    /** Non-null while a claim is still cancellable. The merge has not been written yet. */
    undoToastText: String? = null,
    onUndoClaim: () -> Unit = {},
    /** How a finished claim ended, when that needs saying (someone else won it, or it couldn't be confirmed). */
    claimNoticeText: String? = null,
    onDismissClaimNotice: () -> Unit = {},
    /** "Recorded $7.88 to Cynthia", after paying back from the Overpaid card. */
    paidBackText: String? = null,
    // A route-owned prompt at the very top of the feed (make-a-group's "Back to one-time bills").
    topBanner: @Composable () -> Unit = {},
    /** Until someone else joins (the route decides; see `someoneElseJoined`). */
    showInviteCard: Boolean = false,
) {
    val c = EvenlyTheme.colors
    val rowActions = ExpenseRowActions(onOpenExpense, onEditExpense, onDeleteExpense)
    // Saved, so Back from an expense returns to the sub-tab it was opened from.
    var sub by rememberSaveable { mutableStateOf("Active") }
    var showMembers by remember { mutableStateOf(false) }
    // Default open; the collapse choice sticks for the whole visit (state lives above the section so it
    // survives the bills momentarily emptying and re-appearing).
    var claimsExpanded by remember { mutableStateOf(true) }
    var overpaidExpanded by rememberSaveable { mutableStateOf(false) }
    // Hoisted above the Column (not just above the scroll Box) so `populated` is still in scope for the
    // toast padding below, which sits outside the Column but inside the outer fillMaxSize Box.
    val visibleDays =
        days.mapNotNull { day ->
            val active = if (sub == "Settled") emptyList() else day.items.filter { !it.settled }
            val settled = if (sub == "Active") emptyList() else day.items.filter { it.settled }
            if (active.isEmpty() && settled.isEmpty()) null else VisibleDay(day.label, active, settled)
        }
    val populated = state == ExpensesState.Populated && visibleDays.isNotEmpty()
    val allSettled = nothingLeftActive(state, sub, days, filterActive)
    // The identity card pushes the empty state's own button under the nav bar, so the floating one stands in.
    val emptyUnderIdentity = state == ExpensesState.Empty && !filterActive && identityNames.isNotEmpty()
    val showFab = populated || allSettled || emptyUnderIdentity
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page)) {
            EvTopBar(
                title = groupName,
                navIcon = {
                    // Emoji is now decorative — tapping a group icon for settings was a hidden affordance.
                    // Settings has its own obvious gear in the actions.
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        EvIconButton(EvIcons.Back, onBack)
                        if (groupEmoji.isNotBlank()) Text(groupEmoji, fontSize = 22.sp)
                    }
                },
                actions = {
                    EvIconButton(EvIcons.Search, onSearch, label = "Search")
                    // Straight to the native share sheet: the group link now opens a full web page for anyone
                    // without the app, so sharing it is the action we most want people to take.
                    EvIconButton(EvIcons.Share, onShareInvite, label = "Share invite link")
                    EvIconButton(EvIcons.Gear, onOpenSettings, label = "Group settings")
                },
            )
            // The members strip is the one front door for inviting (the top-bar share icon was a second,
            // unlabelled one): a tester's first question in a new group was how to add someone.
            if (members.isNotEmpty()) MembersStrip(members, onOpen = { showMembers = true }, inviteCardShown = showInviteCard)
            // Tab island: a segmented pill below the title (not an underline bar in the app bar), with the
            // advanced-filter funnel beside it so the bar stays uncluttered. This and the top bar are the
            // *only* fixed chrome on the page; see the scroll surface below.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EvSegmented(
                    options = listOf("Active", "All", "Settled"),
                    selected = sub,
                    onSelect = { sub = it },
                    modifier = Modifier.weight(1f),
                )
                FilterFunnel(active = filterActive, onClick = onFilter)
            }

            // One scroll surface for everything under the tabs. The offline banner, the claim card and the
            // "Is this you?" card used to be fixed rows above the feed, so with two of them showing the
            // expense list was left scrolling inside a sliver. They are list items now, and the empty states
            // are items too rather than a branch that replaces the list: that is what keeps the identity
            // question present on every sub-tab, under a filter, and when the feed has nothing in it, which
            // was the reason those cards sat outside the feed in the first place.
            Box(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize()) {
                    // Every prompt above the feed is *one* item under a fixed key, not one item each. The
                    // bills and the unclaimed names arrive from their own flows a beat after the expenses,
                    // and a LazyColumn anchors on the first visible item's key: as separate items they
                    // prepend, pushing themselves above the viewport, so the group opened part-scrolled with
                    // the claim card already off-screen. A stable first key grows downward instead.
                    // It is never zero-height either: the list skips an empty first item and anchors on the
                    // first day instead, which opens the group with the Overpaid card scrolled out of sight.
                    item(key = "feed-header") {
                        Column(Modifier.heightIn(min = 1.dp)) {
                            if (offline) EvBanner("Offline. Your changes will sync.")
                            topBanner()
                            if (showInviteCard) InviteFriendsCard(inviteLink, onShareInvite, onCopyInvite, sharingInvite)
                            if (filterActive) FilterChipRow(onClearFilter)
                            if (unresolvedBills.isNotEmpty()) {
                                UnresolvedBillsSection(unresolvedBills, claimsExpanded, { claimsExpanded = !claimsExpanded }, onOpenBill)
                            }
                            if (identityNames.isNotEmpty()) {
                                IdentityClaimCard(
                                    names = identityNames,
                                    onConfirm = onIdentityConfirm,
                                    onNoneOfThese = onIdentityNoneOfThese,
                                    onSeeAll = onIdentitySeeAll,
                                )
                            } else if (identityFinished) {
                                IdentityClaimDoneNote()
                            }
                            // One prompt at a time, identity first: this strip already stacks the offline
                            // banner, the filter chips, and the unresolved-bills section, and a fifth
                            // interstitial pushes the first expense off the screen even though the page
                            // now scrolls.
                            if (drafts > 0 && !filterActive && sub != "Settled" && identityNames.isEmpty()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(c.blueTint)
                                        .clickable { onOpenDrafts() }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        EvIcon(EvIcons.Edit, size = 16.dp, tint = c.blueText)
                                        Text("Drafts ($drafts)", color = c.blueText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    EvIcon(EvIcons.ChevR, size = 16.dp, tint = c.blueText)
                                }
                            }
                            // Last, right on top of the expenses it adds up with. It is open money, so it
                            // is not under Settled, and it matches no filter.
                            if (overpaid.isNotEmpty() && sub != "Settled" && !filterActive) {
                                OverpaidCard(overpaid, overpaidExpanded, { overpaidExpanded = !overpaidExpanded }, onPayBack)
                            }
                        }
                    }

                    when {
                        state == ExpensesState.Loading || state == ExpensesState.Failed -> {
                            item(key = "loading") {
                                ExpensePlaceholders(state == ExpensesState.Failed, onRetry, Modifier.padding(16.dp))
                            }
                        }

                        filterActive && visibleDays.isEmpty() -> {
                            item(key = "empty-filtered") {
                                EvEmptyState(
                                    icon = EvIcons.Filter,
                                    title = "No matching expenses",
                                    text = "No expenses match the current filter. Clear it to see everything.",
                                    ctaText = "Clear filters",
                                    onCta = onClearFilter,
                                )
                            }
                        }

                        state == ExpensesState.Empty -> {
                            item(key = "empty") {
                                EvEmptyState(
                                    icon = EvIcons.Receipt,
                                    title = "No expenses yet",
                                    text = "Add the first expense and Evenly tracks who owes whom.",
                                    ctaText = "Add expense".takeUnless { emptyUnderIdentity },
                                    onCta = onAdd,
                                )
                            }
                        }

                        allSettled -> {
                            item(key = "all-settled") {
                                EvEmptyState(
                                    icon = EvIcons.Check,
                                    title = "All settled",
                                    text = "Nobody owes anything on these expenses.",
                                    ctaText = "See expenses",
                                    onCta = { sub = "Settled" },
                                )
                            }
                        }

                        visibleDays.isEmpty() -> {
                            item(key = "empty-sub") {
                                EvEmptyState(
                                    icon = EvIcons.Receipt,
                                    title = "Nothing here",
                                    text = "No ${sub.lowercase()} expenses in this group yet.",
                                    ctaText = "Add expense",
                                    onCta = onAdd,
                                )
                            }
                        }

                        else -> {
                            visibleDays.forEachIndexed { i, day ->
                                // A plain item, not a stickyHeader: pinned it overlapped the rows it scrolled
                                // over (its surface band is a near-transparent wash in dark mode). Scrolling with
                                // the content is the familiar pattern and sidesteps the bleed-through entirely.
                                // Keyed by position, not by the label: `dayLabel` prints no year, so two expenses
                                // the same weekday/month/day in different years render the identical string and a
                                // repeated key is an immediate LazyColumn crash, not a cosmetic clash.
                                item(key = "day-$i-${day.label}") { EvDayHeader(day.label) }
                                // Each expense is its own card (side margins + small gap, no hairlines).
                                itemsIndexed(day.active, key = { _, it -> it.id }) { _, it ->
                                    ExpenseRowFrom(it, rowActions)
                                }
                                if (day.settled.isNotEmpty()) {
                                    if (sub == "Settled") {
                                        itemsIndexed(day.settled, key = { _, it -> "s-${it.id}" }) { _, it ->
                                            ExpenseRowFrom(it, rowActions)
                                        }
                                    } else {
                                        item(key = "settled-$i-${day.label}") { SettledTray(day.settled, rowActions) }
                                    }
                                }
                            }
                        }
                    }
                    item(key = "tail") { Spacer(Modifier.height(150.dp)) }
                }
                // Hidden when the empty state shows its own "Add expense" button: two primary
                // add affordances on one screen read as two different actions.
                if (showFab) EvFab(onAdd, Modifier.align(Alignment.BottomEnd).padding(16.dp))
            }
        }
        // Sits above the FAB when it's showing; the FAB is hidden behind the empty state (see `populated`
        // above), so the 92dp FAB clearance would otherwise leave a large, unexplained gap above the nav bar.
        // Swiping the toast away is deliberately not a cancel: only the Undo button is, so a stray gesture
        // can't quietly decide who someone is.
        val toastBottomPadding = if (showFab) 92.dp else 8.dp
        val toastModifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = toastBottomPadding)
        when {
            undoToastText != null -> EvUndoToast(undoToastText, onUndoClaim, toastModifier)

            // A claim that lost the race or couldn't be confirmed has to say so. Nothing was written either
            // way, so the card is still there to try again.
            claimNoticeText != null -> EvUndoToast(claimNoticeText, onDismissClaimNotice, toastModifier, actionLabel = "Got it")

            paidBackText != null -> EvToast(paidBackText, toastModifier)
        }
        if (showMembers) {
            MembersSheet(
                members = members,
                groupName = groupName,
                inviteLink = inviteLink,
                sharingInvite = sharingInvite,
                onInviteWithLink = onShareInvite,
                onCopyInvite = onCopyInvite,
                onAddMember = onAddMember,
                knownPeople = knownPeople,
                onAddKnown = onAddKnown,
                onDismiss = { showMembers = false },
            )
        }
    }
}

/**
 * Active is empty only because every expense is settled. Saying "nothing here" read as a lost expense: one
 * added before anyone joins is settled the moment it is saved.
 */
internal fun nothingLeftActive(
    state: ExpensesState,
    sub: String,
    days: List<ExpenseDayUi>,
    filterActive: Boolean,
): Boolean =
    state == ExpensesState.Populated && sub == "Active" && !filterActive &&
        days.any { it.items.isNotEmpty() } && days.all { day -> day.items.all { it.settled } }

/** A day section narrowed to the current sub-tab (Active/All/Settled). */
private data class VisibleDay(
    val label: String,
    val active: List<ExpenseItemUi>,
    val settled: List<ExpenseItemUi>,
)

/** Thin "Filtered · Clear" affordance shown above the feed when a filter is applied. */
@Composable
private fun FilterChipRow(onClear: () -> Unit) {
    val c = EvenlyTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EvIcon(EvIcons.Filter, size = 14.dp, tint = c.blueText)
            Text("Filtered", color = c.ink2, fontSize = 14.5.sp)
        }
        Text("Clear", color = c.blueText, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { onClear() })
    }
}

/**
 * The feed's signature row: a category-tinted icon tile, the payer attribution (avatar + "X paid · $96"),
 * and a trailing **personal stake** — "you owe" in ink, "you're owed" in blue, or a Settled chip —
 * so the number that matters to the viewer leads.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExpenseRowFrom(
    it: ExpenseItemUi,
    actions: ExpenseRowActions,
) {
    val c = EvenlyTheme.colors
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // Android marks the pressed card with a blue outline; iOS lifts it out of the dim instead.
    val outline = if (menuOpen && !isIOS()) c.blueText else c.border
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        ExpenseRowCard(
            it,
            Modifier
                .clip(ExpenseCardShape)
                .background(c.page)
                .border(1.dp, outline, ExpenseCardShape)
                .combinedClickable(onClick = { actions.onOpen(it.id) }, onLongClick = { menuOpen = true }),
        )
        EvContextMenu(
            expanded = menuOpen,
            onDismiss = { menuOpen = false },
            cornerRadius = 14.dp,
            actions =
                listOf(
                    EvMenuAction("Open", EvIcons.ChevR) { actions.onOpen(it.id) },
                    EvMenuAction(if (it.itemized) "Edit bill" else "Edit expense", EvIcons.Edit) { actions.onEdit(it) },
                    EvMenuAction("Delete", EvIcons.Trash, destructive = true) { confirmDelete = true },
                ),
        )
    }
    if (confirmDelete) {
        DeleteBillSheet(
            body = DELETE_BILL_BODY,
            onConfirm = {
                confirmDelete = false
                actions.onDelete(it.id)
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun ExpenseRowCard(
    it: ExpenseItemUi,
    modifier: Modifier,
) {
    val c = EvenlyTheme.colors
    var showName by rememberSaveable(it.id, it.hiddenTitle != null) { mutableStateOf(false) }
    val hidden = it.hiddenTitle != null && !showName
    val accent = if (hidden) c.ink2 else it.categoryColor ?: c.ink2
    // blueText, not blue: the fill blue sinks into the black dark-mode page at this width.
    val stripColor = c.blueText
    Row(
        modifier
            .fillMaxWidth()
            .then(
                if (it.involved) {
                    Modifier.drawBehind {
                        drawRect(
                            stripColor,
                            size = Size(InvolvedStripWidth.toPx(), size.height),
                        )
                    }
                } else {
                    Modifier
                },
            ).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(when {
                        it.settled -> c.settledTint
                        hidden -> c.surface
                        else -> it.categoryColor?.copy(alpha = 0.14f) ?: c.surface
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            EvIcon(if (it.settled) EvIcons.Check else if (hidden) EvIcons.EyeOff else it.icon, size = 20.dp, tint = if (it.settled) c.settled else accent)
        }
        Column(Modifier.weight(1f)) {
            Text(
                if (showName) it.hiddenTitle ?: it.title else it.title,
                style = MaterialTheme.typography.titleSmall,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (it.payerName.isNotBlank()) EvAvatar(it.payerName, me = it.payerIsMe, size = AvatarSize.Xs)
                // The name gives way before the amount does: a cut-off total reads as a different number.
                Row {
                    Text(
                        it.sub,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.ink2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (it.amountLabel.isNotBlank()) {
                        Text(" · ${it.amountLabel}", style = MaterialTheme.typography.bodyMedium, color = c.ink2, maxLines = 1, softWrap = false)
                    }
                }
            }
            if (hidden) {
                Text(
                    "Show name",
                    Modifier.clickable { showName = true }.padding(vertical = 4.dp),
                    color = c.blueText,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                it.settled -> {
                    EvChip("Settled", variant = ChipVariant.Green, leadingIcon = EvIcons.Check)
                }

                it.stakeLabel != null && it.stakeAmount != null -> {
                    Column(horizontalAlignment = Alignment.End) {
                        // Owed-to-you → green; you-owe → plain ink (white on dark). Blue as
                        // the "you owe" amount sank into the dark page; a neutral ink amount reads clearly and
                        // still lets the amber "you're owed" stand out as the one colour that matters.
                        val stakeColor = if (it.stakeOwedToYou) c.settled else c.ink
                        Text(it.stakeLabel, color = stakeColor, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            it.stakeAmount,
                            color = stakeColor,
                            fontFamily = EvenlyTheme.monoFamily,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                it.amountLabel.isNotBlank() -> {
                    Text(it.amountLabel, color = c.ink2, fontFamily = EvenlyTheme.monoFamily, fontSize = 15.sp)
                }
            }
            if (it.unread) EvDot()
            EvIcon(EvIcons.ChevR, size = 16.dp, tint = c.ink3)
        }
    }
}

@Composable
private fun EvDayHeader(label: String) {
    val c = EvenlyTheme.colors
    Text(
        label,
        Modifier.fillMaxWidth().background(c.surface).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
        color = c.ink2,
        fontSize = 14.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
    )
}

@Composable
private fun SettledTray(
    items: List<ExpenseItemUi>,
    actions: ExpenseRowActions,
) {
    val c = EvenlyTheme.colors
    var open by remember { mutableStateOf(false) }
    Column {
        // A muted (surface-fill) card header so the collapsed settled group reads as secondary to the
        // white active expense cards above it.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(ExpenseCardShape)
                .background(c.surface)
                .border(1.dp, c.border, ExpenseCardShape)
                .clickable { open = !open }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(c.blueTint), contentAlignment = Alignment.Center) {
                EvIcon(EvIcons.Check, size = 20.dp, tint = c.blueText)
            }
            Text("Settled (${items.size})", color = c.ink2, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            EvIcon(if (open) EvIcons.ChevU else EvIcons.ChevD, size = 16.dp, tint = c.ink3)
        }
        if (open) {
            items.forEach { ExpenseRowFrom(it, actions) }
        }
    }
}

/** The advanced-filter funnel that sits beside the tab island; tints when a filter is active. */
@Composable
private fun FilterFunnel(
    active: Boolean,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .size(44.dp)
            .clip(shape)
            .background(if (active) c.blueTint else c.surface)
            .border(1.dp, if (active) c.blue else c.border, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        EvIcon(EvIcons.Filter, "Filter", size = 18.dp, tint = if (active) c.blue else c.ink2)
    }
}

internal object GroupSamples {
    val days =
        listOf(
            ExpenseDayUi(
                "Today",
                listOf(
                    ExpenseItemUi(
                        "1",
                        "Dinner at La Negra",
                        "Andrew paid",
                        EvIcons.Food,
                        24.0,
                        96.0,
                        unread = true,
                        payerName = "Andrew",
                        amountLabel = "\$96.00",
                        categoryColor = categoryColor(ExpenseCategory.FOOD),
                        stakeLabel = "you owe",
                        stakeAmount = "\$24.00",
                    ),
                    ExpenseItemUi(
                        "2",
                        "Airport taxi",
                        "You paid",
                        EvIcons.Car,
                        14.5,
                        58.0,
                        payerName = "You",
                        payerIsMe = true,
                        amountLabel = "\$58.00",
                        categoryColor = categoryColor(ExpenseCategory.TRANSPORT),
                        stakeLabel = "you're owed",
                        stakeAmount = "\$14.50",
                        stakeOwedToYou = true,
                    ),
                ),
            ),
            ExpenseDayUi(
                "Wed, May 22",
                listOf(
                    ExpenseItemUi(
                        "3",
                        "Beach villa — night 2",
                        "Maya paid",
                        EvIcons.Bed,
                        0.0,
                        60.0,
                        settled = true,
                        payerName = "Maya",
                        amountLabel = "\$60.00",
                        categoryColor = categoryColor(ExpenseCategory.LODGING),
                    ),
                    ExpenseItemUi(
                        "4",
                        "Cenote day trip",
                        "Bob paid",
                        EvIcons.Ticket,
                        18.0,
                        72.0,
                        payerName = "Bob",
                        amountLabel = "\$72.00",
                        categoryColor = categoryColor(ExpenseCategory.ENTERTAINMENT),
                        stakeLabel = "you owe",
                        stakeAmount = "\$18.00",
                    ),
                    ExpenseItemUi(
                        "5",
                        "Supermarket run",
                        "You paid",
                        EvIcons.Cart,
                        33.2,
                        41.5,
                        payerName = "You",
                        payerIsMe = true,
                        amountLabel = "\$41.50",
                        categoryColor = categoryColor(ExpenseCategory.GROCERIES),
                        stakeLabel = "you're owed",
                        stakeAmount = "\$33.20",
                        stakeOwedToYou = true,
                    ),
                ),
            ),
        )
}

@Preview
@Composable
private fun GroupExpensesPreview() {
    EvenlyTheme { GroupExpensesTab() }
}
