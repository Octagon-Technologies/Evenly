package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.domain.repository.ExpenseRepository
import app.splitevenly.ui.screen.expense.BillDeletedScreen
import org.koin.compose.koinInject

/**
 * Shows [content] until the bill's deletion arrives, then says so in its place.
 *
 * A deleted bill reads as null, the same as one still loading, so without this a page left open when a
 * friend deletes its bill sits on its loading skeleton for good.
 *
 * A page that deletes the bill itself calls onDeleting first: it leaves on its own, and swapping it out
 * mid-delete would cancel the coroutine that does the leaving.
 */
@Composable
internal fun DeletedBillGate(
    expenseId: String?,
    onLeave: () -> Unit,
    content: @Composable (onDeleting: () -> Unit) -> Unit,
) {
    var deletingHere by remember { mutableStateOf(false) }
    val expenses = koinInject<ExpenseRepository>()
    val deleted =
        expenseId?.let { id ->
            remember(id) { expenses.observeExpenseDeleted(ExpenseId(id)) }.collectAsStateWithLifecycle(false).value
        } ?: false
    if (deleted && !deletingHere) BillDeletedScreen(onBack = onLeave) else content { deletingHere = true }
}

/**
 * Leaves [screen], whose bill is gone, along with the bill's details if they sit underneath: those show the
 * same message, so stopping there would look like the button did nothing.
 */
internal fun NavHostController.leaveDeletedBill(screen: NavBackStackEntry) {
    if (isOn(screen) && !popBackStack<Route.ExpenseDetail>(inclusive = true)) goBack(screen)
}
