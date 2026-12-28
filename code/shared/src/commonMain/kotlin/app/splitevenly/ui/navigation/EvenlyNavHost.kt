package app.splitevenly.ui.navigation

import androidx.compose.foundation.background
import app.splitevenly.domain.expense.billWebPageUrl
import app.splitevenly.ui.theme.EvenlyTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.NavOptionsBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.splitevenly.core.error.AppResult
import app.splitevenly.domain.auth.AccountStatus
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.platform.PlaceholderClaimSources
import app.splitevenly.core.id.GroupId
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.ui.screen.auth.AccountProgressScreen
import kotlinx.coroutines.flow.first
import app.splitevenly.ui.screen.bill.BillNext
import app.splitevenly.ui.screen.group.FilterRoute
import app.splitevenly.ui.screen.group.GroupHomeScreen
import app.splitevenly.ui.screen.group.SearchRoute
import app.splitevenly.ui.screen.home.HomeFilter
import org.koin.compose.koinInject

/**
 * Root NavHost (06 §4.5). Screens are decoupled from navigation — each takes plain callbacks, wired
 * here to [navController]. Sheets render as full-screen destinations over a surface for the static UI;
 * dialog overlays + deep links are layered in during the wiring phase.
 */
@Composable
fun EvenlyNavHost(
    navController: NavHostController = rememberNavController(),
    startDestination: Route = Route.SignIn,
    modifier: Modifier = Modifier,
) {
    val auth = koinInject<AuthSession>()
    // NavHost remembers its graph. Its destination lambdas must see the current account after
    // sign-out and the next sign-in, never the one captured when the graph was built.
    val account by rememberUpdatedState(rememberAccountEntry(auth))
    val admitting by auth.admittingAccount.collectAsStateWithLifecycle(initialValue = false)
    val topEntry by navController.currentBackStackEntryAsState()
    val destination = account.destination
    LaunchedEffect(topEntry, account, destination, account.successShown) {
        val current = topEntry?.destination ?: return@LaunchedEffect
        val atEmail = current.hasRoute<Route.MagicLink>()
        val signingIn = current.hasRoute<Route.SignIn>() || current.hasRoute<Route.Welcome>() || atEmail
        val target = when {
            account.userId == null -> if (signingIn) return@LaunchedEffect else Route.SignIn
            destination == null -> return@LaunchedEffect
            destination == AccountDestination.Retry || destination == AccountDestination.PendingDeletion -> Route.Home
            atEmail && !account.successShown -> return@LaunchedEffect
            destination == AccountDestination.Setup -> Route.Onboarding
            signingIn || current.hasRoute<Route.Onboarding>() -> Route.Home
            else -> return@LaunchedEffect
        }
        if (target == Route.Home && current.hasRoute<Route.Home>()) return@LaunchedEffect
        if (target == Route.Onboarding && current.hasRoute<Route.Onboarding>()) return@LaunchedEffect
        navController.navigate(target) { popUpTo(navController.graph.id) }
    }
    if (destination == AccountDestination.Home) {
        OpenPendingInvite(navController)
        val uriHandler = LocalUriHandler.current
        OpenPendingQuickSplit(navController, onFallbackToWeb = { uriHandler.openUri(billWebPageUrl(it)) })
    }
    // Screens cross-fade, so mid-fade whatever is behind them shows. Without this it is the window's launch blue.
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier.background(EvenlyTheme.colors.page),
    ) {
        composable<Route.Welcome> {
            if (admitting || account.userId != null) AccountProgressScreen() else WelcomeRoute(onFinished = {
                navController.navigate(Route.SignIn) { popUpTo(Route.Welcome) { inclusive = true } }
            })
        }
        composable<Route.SignIn> {
            SignInRoute(
                checkingAccount = admitting || account.userId != null,
                onEmail = { navController.navigate(Route.MagicLink) { launchSingleTop = true } },
            )
        }
        composable<Route.MagicLink> { entry ->
            MagicLinkRoute(
                checkingAccount = admitting || account.userId != null,
                success = account.destination == AccountDestination.Home || account.destination == AccountDestination.Setup,
                onSuccess = { account.successShown = true },
                onBack = { navController.goBack(entry) },
            )
        }
        composable<Route.Onboarding> {
            if (account.destination == AccountDestination.Setup) {
                OnboardingRoute(onFinished = { account.result = AppResult.Ok(AccountStatus(needsOnboarding = false)) })
            } else {
                AccountProgressScreen()
            }
        }

        // Home is also the cold-start destination. Never compose the shell behind an unresolved
        // account, even if a restored session or debug login picked Home before the graph existed.
        composable<Route.Home> { entry ->
            if (account.destination != AccountDestination.Home) {
                AccountGateRoute(account, onSignedOut = { navController.returnToSignIn() })
                return@composable
            }
            MainShell(
                onOpenGroup = { navController.open(entry, Route.GroupHome(it)) },
                onOpenQuickSplit = { groupId, expenseId -> if (navController.isOn(entry)) navController.openQuickSplit(groupId, expenseId) },
                onNewGroup = { navController.open(entry, Route.NewGroup) },
                onJoin = { navController.open(entry, Route.JoinByLink) },
                onSplitBill = { navController.open(entry, Route.QuickSplitNew) },
                onOpenPutAway = { filter, showDeleted -> navController.open(entry, Route.PutAway(filter.key, showDeleted)) },
                onSignedOut = { navController.returnToSignIn() },
                onSignIn = { navController.open(entry, Route.SignIn) },
                onEditPaymentApps = { navController.open(entry, Route.PaymentHandles) },
                onSendFeedback = { navController.open(entry, Route.Feedback) },
                onBlockedPeople = { navController.open(entry, Route.BlockedPeople) },
                onEditExpense = { gid, eid, itemized ->
                    navController.open(entry, if (itemized) Route.SplitBill(gid, eid) else Route.EditExpense(gid, eid))
                },
                onOpenPerson = { key, scope -> navController.open(entry, Route.Person(key, scope)) },
                onOpenPayments = { scope -> navController.open(entry, Route.Payments(scope)) },
                onShareQuickSplit = { gid, eid -> navController.open(entry, Route.ShareBillLink(gid, eid)) },
                onMakeGroup = { anchor, preselect -> navController.open(entry, Route.MakeGroup(anchor, preselect)) },
            )
            AnalyticsConsentPrompt()
        }
        composable<Route.Person> { entry ->
            val r = entry.toRoute<Route.Person>()
            PersonRoute(
                personKey = r.personKey,
                initialScope = r.scope,
                onSettle = { key, scope, currency -> navController.open(entry, Route.SettlePerson(key, scope, currency)) },
                onBack = { navController.goBack(entry) },
                onCombine = { navController.open(entry, Route.CombinePerson(r.personKey)) },
                onOpenExpense = { e ->
                    if (!navController.isOn(entry)) return@PersonRoute
                    if (e.isQuick) {
                        navController.openQuickSplit(
                            e.groupId,
                            e.expenseId,
                        )
                    } else {
                        navController.navigate(Route.ExpenseDetail(e.groupId, e.expenseId))
                    }
                },
            )
        }
        composable<Route.Payments> { entry ->
            PaymentsRoute(initialScope = entry.toRoute<Route.Payments>().scope, onBack = { navController.goBack(entry) })
        }
        composable<Route.CombinePerson> { entry ->
            CombineRoute(
                personKey = entry.toRoute<Route.CombinePerson>().personKey,
                onBack = { navController.goBack(entry) },
                onDone = { navController.popBackStack<Route.Person>(inclusive = true) },
            )
        }
        composable<Route.NewGroup> { entry ->
            NewGroupRoute(
                onDismiss = { navController.goBack(entry) },
                onCreated = { id -> navController.navigate(Route.GroupHome(id)) { popUpTo(Route.Home) } },
            )
        }
        composable<Route.MakeGroup> { entry ->
            val r = entry.toRoute<Route.MakeGroup>()
            MakeGroupRoute(
                anchorGroupId = r.anchorGroupId,
                preselect = r.preselect,
                onBack = { navController.goBack(entry) },
                // Into the new group, with Home underneath: Back from it should not land on the picker again.
                onOpenGroup = { id -> navController.navigate(Route.GroupHome(id)) { popUpTo<Route.Home>() } },
            )
        }
        composable<Route.QuickSplitNew> { entry ->
            QuickSplitNewRoute(
                onBack = { navController.goBack(entry) },
                // The names step stays underneath: Back from the bill step returns to it to fix the list.
                onCreated = { id -> navController.navigate(Route.AddExpense(id)) { launchSingleTop = true } },
            )
        }
        composable<Route.QuickSplit> { entry ->
            val r = entry.toRoute<Route.QuickSplit>()
            QuickSplitRoute(r.groupId, r.justCreated, navController, onBack = { navController.goBack(entry) })
        }
        composable<Route.PutAway> { entry ->
            val r = entry.toRoute<Route.PutAway>()
            PutAwayRoute(
                filter = HomeFilter.fromKey(r.filter),
                startOnDeleted = r.showDeleted,
                onBack = { navController.goBack(entry) },
                onOpenGroup = { navController.open(entry, Route.GroupHome(it)) },
                onOpenQuickSplit = { groupId, expenseId -> if (navController.isOn(entry)) navController.openQuickSplit(groupId, expenseId) },
            )
        }
        composable<Route.JoinByLink> { entry ->
            JoinByLinkRoute(
                onDismiss = { navController.goBack(entry) },
                onResolved = { token -> navController.open(entry, Route.Join(token)) },
            )
        }
        composable<Route.Join> { entry ->
            val r = entry.toRoute<Route.Join>()
            JoinRoute(
                token = r.token,
                onDismiss = { navController.goBack(entry) },
                onMyGroups = { navController.navigate(Route.Home) { popUpTo(Route.Home) { inclusive = true } } },
                onOpenGroup = { receipt ->
                    navController.navigate(Route.GroupHome(receipt.groupId.value)) { popUpTo(Route.Home) }
                    navController.currentBackStackEntry?.groupArrival()?.receipt = receipt
                },
            )
        }

        // ── Group ───────────────────────────────────────────────────────
        composable<Route.GroupHome> { entry ->
            val r = entry.toRoute<Route.GroupHome>()
            QuickSplitGuard(
                groupId = r.groupId,
                onQuickSplit = {
                    navController.navigate(Route.QuickSplit(r.groupId)) { popUpTo<Route.GroupHome> { inclusive = true } }
                },
            ) {
                GroupHomeScreen(
                    groupId = r.groupId,
                    initialTab = GroupTab.entries.firstOrNull { it.name == r.tab } ?: GroupTab.Expenses,
                    onBack = { navController.goBack(entry) },
                    onAdd = { navController.open(entry, Route.AddExpense(r.groupId)) },
                    onOpenExpense = { navController.open(entry, Route.ExpenseDetail(r.groupId, it)) },
                    onEditExpense = { id, itemized ->
                        navController.open(entry, if (itemized) Route.SplitBill(r.groupId, id) else Route.EditExpense(r.groupId, id))
                    },
                    onOpenBill = { if (navController.isOn(entry)) navController.openAssign(r.groupId, it, null) },
                    onSearch = { navController.open(entry, Route.Search(r.groupId)) },
                    onOpenSettings = { navController.open(entry, Route.GroupSettings(r.groupId)) },
                    onClaimNames = {
                        navController.open(entry, Route.Reconcile(r.groupId, source = PlaceholderClaimSources.GROUP_HOME))
                    },
                    onSeeAllGroups = {
                        RootTabRequest.pending.value = RootTab.People
                        navController.popBackStack(Route.Home, inclusive = false)
                    },
                    onOpenPerson = { key, scope -> navController.open(entry, Route.Person(key, scope)) },
                    onOpenPayments = { scope -> navController.open(entry, Route.Payments(scope)) },
                )
            }
        }
        composable<Route.Search> { entry ->
            val r = entry.toRoute<Route.Search>()
            SearchRoute(
                groupId = r.groupId,
                onBack = { navController.goBack(entry) },
                onOpenExpense = { navController.open(entry, Route.ExpenseDetail(r.groupId, it)) },
            )
        }

        // ── Expense ─────────────────────────────────────────────────────
        composable<Route.ExpenseDetail> { entry ->
            val r = entry.toRoute<Route.ExpenseDetail>()
            DeletedBillGate(r.expenseId, onLeave = { navController.leaveDeletedBill(entry) }) { onDeleting ->
                // Pull down to fetch the latest. The detail screen draws under the status bar.
                SyncRefresh(underStatusBar = true) {
                    ExpenseDetailRoute(
                        groupId = r.groupId,
                        expenseId = r.expenseId,
                        onBack = { navController.goBack(entry) },
                        onEdit = { navController.open(entry, Route.EditExpense(r.groupId, r.expenseId)) },
                        // The top bar's share icon covers the QR path, so picking skips the chooser.
                        onOpenClaim = { itemId -> if (navController.isOn(entry)) navController.openAssign(r.groupId, r.expenseId, itemId) },
                        onShareItems = { navController.open(entry, Route.ShareBillLink(r.groupId, r.expenseId)) },
                        onEditBill = { navController.open(entry, Route.SplitBill(r.groupId, r.expenseId)) },
                        onDeleting = onDeleting,
                        onDeleted = { navController.goBack(entry) },
                        onOpenGroupSettings = { navController.open(entry, Route.GroupSettings(r.groupId)) },
                    )
                }
            }
        }
        composable<Route.AddExpense> { entry ->
            val r = entry.toRoute<Route.AddExpense>()
            val quickSplit = rememberIsQuickSplit(r.groupId)
            // A new quick split keeps its names step under the editor for Back; once the bill is saved, that
            // step goes too, so Back from the bill lands on Home rather than on the names.
            val leaveEditor: NavOptionsBuilder.() -> Unit = {
                if (navController.hasQuickSplitNamesStep()) {
                    popUpTo<Route.QuickSplitNew> { inclusive = true }
                } else {
                    popUpTo(Route.AddExpense(r.groupId, r.draftId)) { inclusive = true }
                }
            }
            AddExpenseRoute(
                groupId = r.groupId,
                onBack = { navController.goBack(entry) },
                // A quick split's bill goes straight to sharing: the link is the whole point of it (mockup 4).
                onSaved = {
                    if (quickSplit) {
                        navController.navigate(Route.QuickSplit(r.groupId, justCreated = true), leaveEditor)
                    } else {
                        navController.goBack(entry)
                    }
                },
                // An itemized ("By what each had") save creates the bill in-place, then asks how people will
                // pick its items, replacing this editor on the back stack so Back lands on the group, not here.
                // The review screen already asked how people will pick, so those saves skip the chooser and
                // land over the bill's details: Back from assigning or sharing returns to the bill.
                onCreatedBill = { newId, next ->
                    when (next) {
                        BillNext.Choose -> {
                            navController.navigate(Route.FinishBill(r.groupId, newId, justSaved = true), leaveEditor)
                        }

                        BillNext.Assign, BillNext.Share -> {
                            navController.navigate(Route.ExpenseDetail(r.groupId, newId), leaveEditor)
                            navController.navigate(
                                if (next == BillNext.Assign) Route.ClaimBill(r.groupId, newId) else Route.ShareBillLink(r.groupId, newId),
                            )
                        }
                    }
                },
                // The duplicate card's "Open that one" means "don't add this": it replaces the editor, whose
                // draft would not survive a push anyway, so Back lands where Add expense started.
                onOpenExpense = { gid, eid -> navController.open(entry, Route.ExpenseDetail(gid, eid), leaveEditor) },
            )
        }
        composable<Route.EditExpense> { entry ->
            val r = entry.toRoute<Route.EditExpense>()
            DeletedBillGate(r.expenseId, onLeave = { navController.leaveDeletedBill(entry) }) {
                EditExpenseRoute(groupId = r.groupId, expenseId = r.expenseId, onBack = {
                    navController.goBack(entry)
                }, onSaved = { navController.goBack(entry) })
            }
        }

        // ── Split the bill (itemized) ───────────────────────────────────
        composable<Route.SplitBill> { entry ->
            val r = entry.toRoute<Route.SplitBill>()
            DeletedBillGate(r.expenseId, onLeave = { navController.leaveDeletedBill(entry) }) {
                BillEditRoute(
                    groupId = r.groupId,
                    expenseId = r.expenseId,
                    onBack = { navController.goBack(entry) },
                    onCreated = { newId ->
                        navController.navigate(Route.FinishBill(r.groupId, newId, justSaved = true)) {
                            popUpTo(Route.SplitBill(r.groupId, r.expenseId)) { inclusive = true }
                        }
                    },
                )
            }
        }
        composable<Route.FinishBill> { entry ->
            val r = entry.toRoute<Route.FinishBill>()
            BillChooserRoute(
                expenseId = r.expenseId,
                justSaved = r.justSaved,
                onBack = { navController.goBack(entry) },
                onAssignOnPhone = { navController.open(entry, Route.ClaimBill(r.groupId, r.expenseId)) },
                onShowQr = { navController.open(entry, Route.ShareBillLink(r.groupId, r.expenseId)) },
            )
        }
        composable<Route.ClaimBill> { entry ->
            val r = entry.toRoute<Route.ClaimBill>()
            val quick = rememberIsQuickSplit(r.groupId)
            val focusRequest by entry.savedStateHandle.getStateFlow<String?>(FOCUS_ITEM_KEY, null).collectAsStateWithLifecycle()
            DeletedBillGate(r.expenseId, onLeave = { navController.leaveDeletedBill(entry) }) {
                // Pull down to see what others claimed meanwhile. The assign screen draws under the status bar.
                SyncRefresh(underStatusBar = true) {
                    BillAssignRoute(
                        groupId = r.groupId,
                        expenseId = r.expenseId,
                        focusItemId = r.focusItemId,
                        focusRequest = focusRequest,
                        onFocusConsumed = { entry.savedStateHandle[FOCUS_ITEM_KEY] = null },
                        onBack = { navController.goBack(entry) },
                        onReviewEdits = { navController.open(entry, Route.ReviewBillEdits(r.groupId, r.expenseId)) },
                        onFinish = { navController.exitBillFlow(r.groupId, r.expenseId, quick) },
                    )
                }
            }
        }
        composable<Route.BillReview> { entry ->
            val r = entry.toRoute<Route.BillReview>()
            val groups = koinInject<GroupRepository>()
            LaunchedEffect(r.groupId, r.expenseId) {
                val quick = groups.observeGroup(GroupId(r.groupId)).first()?.isQuick == true
                navController.exitBillFlow(r.groupId, r.expenseId, quick)
            }
            Box(Modifier.fillMaxSize().background(EvenlyTheme.colors.page))
        }

        composable<Route.ReviewBillEdits> { entry ->
            val r = entry.toRoute<Route.ReviewBillEdits>()
            BillReviewEditsRoute(r.groupId, r.expenseId, onBack = { navController.goBack(entry) })
        }
        composable<Route.BillClaimProgress> { entry ->
            val r = entry.toRoute<Route.BillClaimProgress>()
            val quick = rememberIsQuickSplit(r.groupId)
            BillClaimProgressRoute(
                groupId = r.groupId,
                expenseId = r.expenseId,
                onBack = { navController.goBack(entry) },
                onAssignItem = { itemId -> if (navController.isOn(entry)) navController.openAssign(r.groupId, r.expenseId, itemId) },
                onFinish = { navController.exitBillFlow(r.groupId, r.expenseId, quick) },
            )
        }
        composable<Route.ShareBillLink> { entry ->
            val r = entry.toRoute<Route.ShareBillLink>()
            ShareBillLinkRoute(
                groupId = r.groupId,
                expenseId = r.expenseId,
                onBack = { navController.goBack(entry) },
                // The group invite is the OTHER link (§2.9) and lives with the group, not the bill.
                onInviteToGroup = { navController.open(entry, Route.GroupSettings(r.groupId)) },
                onSeeProgress = { navController.open(entry, Route.BillClaimProgress(r.groupId, r.expenseId)) },
            )
        }

        // ── Settle ──────────────────────────────────────────────────────
        composable<Route.SettlePerson> { entry ->
            val r = entry.toRoute<Route.SettlePerson>()
            SettlePersonRoute(
                personKey = r.personKey,
                scopeKey = r.scope,
                initialCurrency = r.currency,
                onBack = { navController.goBack(entry) },
                onSettled = { navController.goBack(entry) },
            )
        }

        // ── Settings / reconcile ────────────────────────────────────────
        composable<Route.GroupSettings> { entry ->
            val sgRoute = entry.toRoute<Route.GroupSettings>()
            val sgGroupId = sgRoute.groupId
            GroupSettingsRoute(
                groupId = sgGroupId,
                onBack = { navController.goBack(entry) },
                onLeft = { navController.navigate(Route.Home) { popUpTo(Route.Home) { inclusive = true } } },
                onEditCategories = { navController.open(entry, Route.EditCategories(sgGroupId)) },
            )
        }
        composable<Route.EditCategories> { entry ->
            val ecGroupId = entry.toRoute<Route.EditCategories>().groupId
            EditCategoriesRoute(
                groupId = ecGroupId,
                onBack = { navController.goBack(entry) },
            )
        }
        composable<Route.PaymentHandles> { entry ->
            PaymentHandlesRoute(onBack = { navController.goBack(entry) })
        }
        composable<Route.Feedback> { entry ->
            FeedbackRoute(onBack = { navController.goBack(entry) })
        }
        composable<Route.BlockedPeople> { entry ->
            BlockedPeopleRoute(onBack = { navController.goBack(entry) })
        }
        composable<Route.Reconcile> { entry ->
            val r = entry.toRoute<Route.Reconcile>()
            ReconcileRoute(
                groupId = r.groupId,
                source = r.source,
                onBack = { navController.goBack(entry) },
                onDone = { navController.goBack(entry) },
            )
        }
    }
    // Over the graph, not inside one screen: a saved expense can end on the group, its bill or Home.
    // App.kt hosts this in a full-screen Box, so a sibling draws on top.
    if (destination == AccountDestination.Home) AfterSaveAskHost(topEntry?.destination)
}

private fun NavHostController.returnToSignIn() {
    if (currentDestination?.hasRoute<Route.Home>() == true) navigate(Route.SignIn) { popUpTo(graph.id) }
}

/** SavedStateHandle key carrying an "Assign it" request back to an assign visit already on the stack. */
private const val FOCUS_ITEM_KEY = "assign_focus_item"

/**
 * Open the phone accordion for this bill, focused on [itemId]. If a visit is already on the stack
 * (review or progress was pushed from it), pop back to it and hand it the focus, so its completion
 * order survives and no duplicate assign screen sits underneath.
 */
private fun NavHostController.openAssign(
    groupId: String,
    expenseId: String,
    itemId: String?,
) {
    val existing = runCatching { getBackStackEntry<Route.ClaimBill>() }.getOrNull()
    if (existing != null && existing.toRoute<Route.ClaimBill>().expenseId == expenseId) {
        existing.savedStateHandle[FOCUS_ITEM_KEY] = itemId
        popBackStack<Route.ClaimBill>(inclusive = false)
    } else {
        navigate(Route.ClaimBill(groupId, expenseId, focusItemId = itemId))
    }
}

/**
 * Leave the bill flow onto this bill's details, with only group home underneath: Back from details
 * lands on the group even when the flow was opened from details, with no duplicate detail route.
 */
private fun NavHostController.exitBillFlow(
    groupId: String,
    expenseId: String,
    quick: Boolean,
) {
    if (quick) {
        navigate(Route.QuickSplit(groupId)) {
            popUpTo<Route.Home> { inclusive = false }
        }
        return
    }
    val groupEntry = runCatching { getBackStackEntry<Route.GroupHome>() }.getOrNull()
    if (groupEntry?.toRoute<Route.GroupHome>()?.groupId != groupId) {
        navigate(Route.GroupHome(groupId)) { popUpTo<Route.Home> { inclusive = false } }
    }
    navigate(Route.ExpenseDetail(groupId, expenseId)) {
        popUpTo<Route.GroupHome> { inclusive = false }
    }
}

/**
 * Opens the join screen for an invite link the app was launched or resumed with ([PendingInvite]).
 * Waits while the user is still on a sign-in or onboarding screen, because joining needs an account.
 */
@Composable
private fun OpenPendingInvite(navController: NavHostController) {
    val token by PendingInvite.token.collectAsStateWithLifecycle()
    val entry by navController.currentBackStackEntryAsState()
    val destination = entry?.destination
    LaunchedEffect(token, destination) {
        val t = token ?: return@LaunchedEffect
        val d = destination ?: return@LaunchedEffect
        val inAuth =
            d.hasRoute<Route.Welcome>() || d.hasRoute<Route.SignIn>() ||
                d.hasRoute<Route.MagicLink>() || d.hasRoute<Route.Onboarding>()
        if (inAuth) return@LaunchedEffect
        PendingInvite.consume()
        navController.navigate(Route.Join(t))
    }
}
