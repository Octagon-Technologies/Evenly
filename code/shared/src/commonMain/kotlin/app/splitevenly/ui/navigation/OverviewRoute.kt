package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.time.localToday
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.expense.CategoryDefaults
import app.splitevenly.domain.repository.CategoryRepository
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.domain.repository.GroupRepository
import app.splitevenly.ui.screen.group.GroupOverviewTab
import app.splitevenly.ui.screen.group.buildCategorySpend
import app.splitevenly.ui.screen.group.buildGroupHistory
import app.splitevenly.ui.screen.group.buildOverview
import app.splitevenly.ui.screen.group.buildPersonalCategorySpend
import app.splitevenly.ui.screen.group.buildPersonalHistory
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Overview tab, wired: streams the group + expenses (with shares) + members + balances into the
 * aggregates and the Personal/Group spending tracker (your share vs the whole group's totals).
 */
@OptIn(ExperimentalTime::class)
@Composable
fun OverviewRoute(groupId: String, onBack: () -> Unit) {
    val expenses = koinInject<ExpenseRepository>()
    val groups = koinInject<GroupRepository>()
    val categoriesRepo = koinInject<CategoryRepository>()
    val auth = koinInject<AuthSession>()
    val gid = remember(groupId) { GroupId(groupId) }
    val group by remember(gid) { groups.observeGroup(gid) }.collectAsStateWithLifecycle(null)
    val expensesWithShares by remember(gid) { expenses.observeExpensesWithShares(gid) }.collectAsStateWithLifecycle(emptyList())
    val members by remember(gid) { groups.observeMembers(gid) }.collectAsStateWithLifecycle(emptyList())
    val balances by remember(gid) { expenses.observeBalances(gid) }.collectAsStateWithLifecycle(emptyList())
    val categories by remember(gid) { categoriesRepo.observeCategories(gid) }.collectAsStateWithLifecycle(CategoryDefaults.all)
    val userId by auth.currentUserId.collectAsStateWithLifecycle()
    val today = remember { Clock.System.localToday() }

    val all = expensesWithShares.map { it.expense }
    val currencies = all.map { it.currency }.distinct().sorted()
    var selected by remember(gid) { mutableStateOf<String?>(null) }
    val ui = buildOverview(group, all, members, balances, today, selected?.takeIf { it in currencies })
    val shown = expensesWithShares.filter { it.expense.currency == ui.currencyCode }
    val expenseList = shown.map { it.expense }
    GroupOverviewTab(
        groupEmoji = ui.groupEmoji,
        groupName = ui.groupName,
        personalSpend = buildPersonalCategorySpend(shown, userId, categories),
        groupSpend = buildCategorySpend(expenseList, categories),
        personalHistory = buildPersonalHistory(shown, userId, categories),
        groupHistory = buildGroupHistory(expenseList, categories),
        byDay = ui.byDay,
        byMember = ui.byMember,
        totalSubunits = ui.totalSubunits,
        expenseCount = ui.expenseCount,
        perPersonSubunits = ui.perPersonSubunits,
        currencyCode = ui.currencyCode,
        currencies = currencies,
        onCurrency = { selected = it },
        balances = ui.balances,
        onBack = onBack,
    )
}
