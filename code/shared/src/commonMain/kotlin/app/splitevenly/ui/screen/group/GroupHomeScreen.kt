package app.splitevenly.ui.screen.group

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.splitevenly.core.id.GroupId
import app.splitevenly.data.claim.ClaimStatus
import app.splitevenly.data.claim.PlaceholderClaimCoordinator
import app.splitevenly.data.claim.joinNames
import app.splitevenly.data.remote.supabase.HydrationTracker
import app.splitevenly.data.remote.supabase.ListReadiness
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.group.InviteLink
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.platform.PlatformShare
import app.splitevenly.ui.components.AvatarSize
import app.splitevenly.ui.components.BottomNavItem
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvAvatar
import app.splitevenly.ui.components.EvAvatarStack
import app.splitevenly.ui.components.EvBottomNav
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.EvSkeleton
import app.splitevenly.ui.components.EvSpinner
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.LocalSheetDockedAboveNav
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.navigation.GroupArrival
import app.splitevenly.ui.navigation.GroupDeletedRoute
import app.splitevenly.ui.navigation.GroupTab
import app.splitevenly.ui.navigation.JoinReceipt
import app.splitevenly.ui.navigation.OverviewRoute
import app.splitevenly.ui.navigation.SyncRefresh
import app.splitevenly.ui.navigation.rememberInviteCheck
import app.splitevenly.ui.theme.EvMotion
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** Persists the active group tab by name across a pushed-then-popped sub-screen (see the `tab` state). */
private val GroupTabSaver = Saver<GroupTab, String>(save = { it.name }, restore = { GroupTab.valueOf(it) })

/**
 * Group home host (design §0). The four tabs (Expenses/Balances/Conflicts/Overview) are state inside
 * this one destination — the bottom nav switches them; the back stack is unaffected. Each tab is a
 * self-contained smart route that streams its own data, so this host is DI-driven (no `@Preview`; the
 * individual tabs have their own previews).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun GroupHomeScreen(
    groupId: String = "1",
    initialTab: GroupTab = GroupTab.Expenses,
    onBack: () -> Unit = {},
    onAdd: () -> Unit = {},
    onOpenExpense: (String) -> Unit = {},
    /** Long-press "Edit": the amount editor for a plain expense, the bill editor for an itemized one. */
    onEditExpense: (expenseId: String, itemized: Boolean) -> Unit = { _, _ -> },
    onOpenBill: (String) -> Unit = {},
    onSearch: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    /** "See all N" on the identity card, and the settings row, both open the full-screen list. */
    onClaimNames: () -> Unit = {},
    /** The Balances tab is People fixed to this group; these leave it for People-wide screens. */
    onSeeAllGroups: () -> Unit = {},
    onOpenPerson: (personKey: String, scope: String) -> Unit = { _, _ -> },
    onOpenPayments: (scope: String) -> Unit = {},
) {
    val c = EvenlyTheme.colors
    // Saved so leaving a tab for a pushed screen (an expense, settle, bill) and coming back returns to
    // that same tab instead of resetting to initialTab. Stored by name (enum savers are Native-fragile).
    var tab by rememberSaveable(stateSaver = GroupTabSaver) { mutableStateOf(initialTab) }
    val groups = koinInject<GroupRepository>()
    val expenses = koinInject<ExpenseRepository>()
    val hydration = koinInject<HydrationTracker>()
    val arrival = viewModel { GroupArrival() }
    val receipt = arrival.receipt
    val claims = koinInject<PlaceholderClaimCoordinator>()
    val claim by claims.status.collectAsStateWithLifecycle()
    val pending by remember(groupId) {
        hydration.observePendingGroup(groupId).map { it ?: ListReadiness.Ready }
    }.collectAsStateWithLifecycle(null)
    val undo = (claim as? ClaimStatus.Undoable)?.takeIf { it.groupId.value == groupId }
    val joiningAs = receipt?.claimed?.isNotEmpty() == true && when (val current = claim) {
        is ClaimStatus.Undoable -> undo != null && current.targets.map { it.placeholderUserId.value }.toSet() == receipt.claimed.keys
        is ClaimStatus.Confirming -> current.groupId == receipt.groupId && current.name == joinNames(receipt.claimed.values.toList())
        else -> false
    }
    val joinedText = when {
        receipt == null || receipt.alreadyMember -> null
        receipt.claimed.isEmpty() || joiningAs -> receipt.message
        else -> null
    }
    // Keep the preview for a failed pull and for the whole undo window. Don't repeat it on Back.
    LaunchedEffect(receipt, pending, joiningAs) {
        if (receipt != null && pending == ListReadiness.Ready && !joiningAs) {
            delay(3_000)
            arrival.receipt = null
        }
    }
    // Tombstone included: someone else's delete can arrive from sync while this person is standing in
    // the group, and the tabs below would otherwise render against a group that no longer exists.
    val group by remember(groupId) {
        groups.observeGroupIncludingDeleted(GroupId(groupId))
    }.collectAsStateWithLifecycle(null)
    val editConflicts by remember(groupId) { expenses.observeEditConflicts(GroupId(groupId)) }.collectAsStateWithLifecycle(emptyList())
    // Both kinds of conflict surface in the one Conflicts tab: retroactive-member *and* edit-collisions.
    val conflictCount = editConflicts.size
    // If the conflicts clear while the tab is open, fall back to Expenses so we don't show a blank tab.
    if (conflictCount == 0 && tab == GroupTab.Conflicts) tab = GroupTab.Expenses

    // The delete gate replaces all four tabs at once, including the Add button: an expense written into
    // a group every other member has already lost is worse than the blank screen this replaces.
    val deletedAt = group?.deletedAt
    if (deletedAt != null) {
        GroupDeletedRoute(
            groupId = groupId,
            groupName = group?.name.orEmpty(),
            groupEmoji = group?.emoji ?: "💸",
            deletedAt = deletedAt,
            deletedBy = group?.deletedBy?.value,
            onBackToGroups = onBack,
        )
        return
    }

    // Expenses is the group's home and the other tabs branch off it, so Back from any of them returns there.
    // While the group is still loading no tab is showing, so Back leaves as usual.
    BackHandler(enabled = tab != GroupTab.Expenses && pending == ListReadiness.Ready) { tab = GroupTab.Expenses }
    val backToExpenses = { tab = GroupTab.Expenses }

    Column(Modifier.fillMaxSize().background(c.page)) {
        StatusBarScrim(c.page)
        // Never mount Overview, balances or the editable roster against the self-only membership cache.
        // Starting their Room subscriptions after this gate also avoids a stale pre-pull emission.
        if (pending != ListReadiness.Ready) {
            if (receipt != null || pending != null) {
                PendingGroupRoute(
                    groupId, receipt, group?.name.orEmpty(), group?.emoji.orEmpty(),
                    failed = pending is ListReadiness.Failed,
                    joiningAs = joiningAs, joinedText = joinedText, undo = joiningAs && undo != null,
                    onBack = onBack, onOpenSettings = onOpenSettings,
                )
            }
            return@Column
        }
        // Pull down on any tab to fetch every group from the server again.
        SyncRefresh(Modifier.weight(1f)) {
            CompositionLocalProvider(LocalSheetDockedAboveNav provides true) {
                Crossfade(targetState = tab, animationSpec = EvMotion.standard()) { current ->
                    when (current) {
                        GroupTab.Expenses -> {
                            GroupExpensesRoute(
                                groupId,
                                onBack,
                                onOpenSettings,
                                onAdd,
                                onOpenExpense,
                                onOpenBill,
                                onSearch,
                                onClaimNames,
                                onEditExpense = { onEditExpense(it.id, it.itemized) },
                                joinedText = joinedText,
                                joiningIds = if (joiningAs) receipt.claimed.keys else emptySet(),
                            )
                        }

                        GroupTab.Balances -> {
                            GroupBalancesRoute(
                                groupId,
                                onBack = backToExpenses,
                                onSeeAllGroups = onSeeAllGroups,
                                onOpenPerson = onOpenPerson,
                                onOpenPayments = onOpenPayments,
                            )
                        }

                        GroupTab.Conflicts -> {
                            GroupConflictsRoute(groupId = groupId, onBack = backToExpenses)
                        }

                        GroupTab.Overview -> {
                            OverviewRoute(groupId, onBack = backToExpenses)
                        }
                    }
                }
            }
        }
        val items =
            buildList {
                add(BottomNavItem("expenses", "Expenses", EvIcons.Receipt))
                add(BottomNavItem("balances", "Balances", EvIcons.Swap))
                if (conflictCount > 0) add(BottomNavItem("conflicts", "Review", EvIcons.Flag, badge = conflictCount))
                add(BottomNavItem("overview", "Overview", EvIcons.Chart))
            }
        EvBottomNav(
            items = items,
            selectedId = tab.name.lowercase(),
            navBarInset = true,
            onSelect = { id ->
                tab =
                    when (id) {
                        "balances" -> GroupTab.Balances
                        "conflicts" -> GroupTab.Conflicts
                        "overview" -> GroupTab.Overview
                        else -> GroupTab.Expenses
                    }
            },
        )
    }
}

@Composable
private fun PendingGroupRoute(
    groupId: String,
    receipt: JoinReceipt?,
    groupName: String,
    groupEmoji: String,
    failed: Boolean,
    joiningAs: Boolean,
    joinedText: String?,
    undo: Boolean,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val auth = koinInject<AuthSession>()
    val hydration = koinInject<HydrationTracker>()
    val claims = koinInject<PlaceholderClaimCoordinator>()
    val checkInvite = rememberInviteCheck()
    val share = koinInject<PlatformShare>()
    val scope = rememberCoroutineScope()
    val name = receipt?.groupName ?: groupName
    val emoji = receipt?.emoji ?: groupEmoji
    val roster = remember(receipt, joiningAs) { receipt?.memberNames(joiningAs).orEmpty() }
    var rosterOpen by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val c = EvenlyTheme.colors

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            EvTopBar(
                title = name,
                navIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        EvIconButton(EvIcons.Back, onBack)
                        if (emoji.isNotBlank()) Text(emoji, fontSize = 22.sp)
                    }
                },
                actions = {
                    if (sharing) {
                        EvSpinner(color = c.blueText)
                    } else {
                        EvIconButton(EvIcons.Share, {
                            sharing = true
                            scope.launch {
                                val token = checkInvite(GroupId(groupId), true)
                                if (token == null) sharing = false
                                else share.shareText(InviteLink.shareMessage(name, token), "Join $name on Evenly") { sharing = false }
                            }
                        }, label = "Share invite link")
                    }
                    EvIconButton(EvIcons.Gear, onOpenSettings, label = "Group settings")
                },
            )
            SyncRefresh(indicatorTop = 0.dp) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    if (roster.isEmpty()) {
                        EvSkeleton(Modifier.padding(bottom = 14.dp), width = 148.dp, height = 28.dp)
                    } else {
                        Row(
                            Modifier.fillMaxWidth().clickable { rosterOpen = true }.padding(bottom = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            EvAvatarStack(roster.take(5), size = AvatarSize.Sm)
                            Text(
                                if (roster.size == 1) "1 person" else "${roster.size} people",
                                Modifier.weight(1f), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            )
                            EvIcon(EvIcons.ChevR, size = 18.dp, tint = c.ink)
                        }
                    }
                    if (joinedText != null) {
                        JoinedNotice(joinedText, if (undo) ({ scope.launch { claims.undo() } }) else null)
                    }
                    ExpensePlaceholders(failed, onRetry = {
                        auth.currentUserId.value?.let { hydration.refreshDetached(it.value) }
                    })
                }
            }
        }
        // The invite has names only. Never manufacture user ids for editing this temporary roster.
        if (rosterOpen) {
            EvSheetScaffold(onDismiss = { rosterOpen = false }, title = "Members", dimBackground = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    roster.forEach { member ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            EvAvatar(member, me = member == "You", size = AvatarSize.Sm)
                            Text(member, color = c.ink, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun JoinedNotice(text: String, onUndo: (() -> Unit)?, modifier: Modifier = Modifier) {
    val c = EvenlyTheme.colors
    Row(
        modifier.fillMaxWidth().padding(bottom = 14.dp)
            .background(c.blueTint, RoundedCornerShape(14.dp))
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 14.dp, vertical = if (onUndo == null) 12.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(24.dp).background(c.blue, CircleShape), contentAlignment = Alignment.Center) {
            EvIcon(EvIcons.Check, size = 14.dp, tint = c.onAccent)
        }
        Text(text, Modifier.weight(1f), color = c.blueText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        if (onUndo != null) EvButton("Undo", onUndo, variant = ButtonVariant.Text)
    }
}

@Composable
internal fun ExpensePlaceholders(failed: Boolean, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Expenses", color = c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
        Column(
            Modifier.semantics { if (!failed) contentDescription = "Loading expenses" },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            repeat(3) {
                Row(
                    Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.border, shape)
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EvSkeleton(width = 40.dp, height = 40.dp, radius = 12.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EvSkeleton(width = 110.dp, height = 14.dp)
                        EvSkeleton(width = 70.dp, height = 11.dp)
                    }
                    EvSkeleton(width = 54.dp, height = 16.dp)
                }
            }
        }
        if (failed) {
            Text("Couldn't load the expenses.", Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp), color = c.ink2)
            EvButton("Try again", onRetry, Modifier.align(Alignment.CenterHorizontally), variant = ButtonVariant.Tonal, small = true)
        }
    }
}
