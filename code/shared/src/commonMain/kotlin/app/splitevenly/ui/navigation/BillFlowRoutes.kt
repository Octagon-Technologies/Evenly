package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import app.splitevenly.core.error.AppResult
import app.splitevenly.domain.expense.unresolvedLines
import app.splitevenly.domain.expense.quickSplitUrl
import app.splitevenly.domain.repository.WebBillLinkRepository
import app.splitevenly.platform.PlatformShare
import org.koin.compose.getKoin
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.id.ExpenseId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.expense.progress
import app.splitevenly.domain.repository.BillRepository
import app.splitevenly.ui.screen.bill.BillChooserScreen
import app.splitevenly.ui.screen.bill.BillChooserState
import app.splitevenly.ui.screen.expense.BillPickUi
import kotlinx.coroutines.flow.flowOf
import org.koin.compose.koinInject

/**
 * The saved-bill chooser, wired (docs/features/split-by-items-flow.md §2 step 4). [justSaved] picks the
 * first-visit copy; every other entry is a returning visit and says so. Renders the skeleton, never
 * nothing, while the bill loads.
 */
@Composable
fun BillChooserRoute(
    expenseId: String,
    justSaved: Boolean,
    onBack: () -> Unit,
    onAssignOnPhone: () -> Unit,
    onShowQr: () -> Unit,
) {
    val bills = koinInject<BillRepository>()
    val eid = remember(expenseId) { ExpenseId(expenseId) }
    val bill by remember(eid) { bills.observeBill(eid) }.collectAsStateWithLifecycle(null)
    val state =
        bill?.let { view ->
            val p = view.progress()
            BillChooserState(
                title = view.expense.title,
                currency = view.expense.currency,
                totalSubunits = view.expense.amountSubunits,
                itemCount = p.itemCount,
                peopleCount = p.peopleCount,
                resolvedCount = p.resolvedCount,
                returning = !justSaved,
            )
        }
    BillChooserScreen(state = state, onBack = onBack, onAssignOnPhone = onAssignOnPhone, onShowQr = onShowQr)
}

/** Expense details' picking card for an itemized bill; null for a plain expense or while loading. */
@Composable
fun rememberBillPick(
    expenseId: ExpenseId,
    isItemized: Boolean,
    me: UserId?,
    quick: Boolean,
    onQr: () -> Unit,
): BillPickUi? {
    val bills = koinInject<BillRepository>()
    val bill by remember(expenseId, isItemized) {
        if (isItemized) bills.observeBill(expenseId) else flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val view = bill ?: return null
    val p = view.progress()
    val koin = getKoin()
    val links = remember { koin.getOrNull<WebBillLinkRepository>() }
    val clipboard = LocalClipboardManager.current
    val share = koinInject<PlatformShare>()
    var url by remember(expenseId) { mutableStateOf<String?>(null) }
    var loading by remember(expenseId) { mutableStateOf(true) }
    var notice by remember(expenseId) { mutableStateOf<String?>(null) }
    var retry by remember(expenseId) { mutableStateOf(0) }
    LaunchedEffect(expenseId, me, retry, quick) {
        loading = true
        notice = null
        url = null
        if (me != null && links != null) {
            val result = links.create(expenseId, me)
            if (result is AppResult.Ok) {
                url = result.value.url?.let { if (quick) quickSplitUrl(it) else it }
                    ?.let { if (it.startsWith("https://") || it.startsWith("http://")) it else "https://$it" }
            }
        }
        loading = false
    }
    fun unavailable() {
        notice = if (loading) "Your link is still being made. Share it in a moment." else "Connect to share the link"
    }
    return BillPickUi(
        itemCount = p.itemCount,
        resolvedCount = p.resolvedCount,
        mePicked = me != null && (view.tabByUser[me] ?: 0L) > 0L,
        unresolved = view.unresolvedLines(),
        everyoneDone = p.everyoneDone,
        url = url,
        loadingLink = loading,
        notice = notice,
        onRetry = { retry++ },
        onCopy = { url?.let { clipboard.setText(AnnotatedString(it)); notice = "Link copied" } ?: unavailable() },
        onShare = { url?.let { share.shareText("Pick what you had on ${view.expense.title}: $it", view.expense.title) } ?: unavailable() },
        onQr = { if (url != null) onQr() else unavailable() },
    )
}
