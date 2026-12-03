package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.splitevenly.core.id.GroupId
import app.splitevenly.core.id.SettlementId
import app.splitevenly.core.id.UserId
import app.splitevenly.domain.auth.AuthSession
import app.splitevenly.domain.repository.SettlementRepository
import app.splitevenly.domain.settlement.SettlementRecord
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentUi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** A list of the viewer's payments and the actions behind it, every one routed to the payment's own group. */
internal class ViewerPayments(
    val list: List<PaymentUi>,
    val preview: suspend (PaymentUi, Long) -> PaymentPreviewUi,
    val save: suspend (PaymentUi, Long) -> String?,
    val remove: (PaymentUi) -> Unit,
    val addProof: (PaymentUi) -> Unit,
    val removeProof: (PaymentUi) -> Unit,
)

/**
 * Every live payment in [groupIds] that the viewer made or received and that [include] keeps, newest first,
 * each with the same action sheet and edit sheet as the settle screen. Payments between two other people are
 * never listed (O7): they can't be changed from here, and a list where most rows do nothing reads as broken.
 *
 * [groupLabel], when set, is added after the date so a list spanning several groups says where each one is.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberViewerPayments(
    groupIds: List<String>,
    nameOf: (UserId) -> String,
    include: (SettlementRecord) -> Boolean = { true },
    groupLabel: ((String) -> String?)? = null,
): ViewerPayments {
    val settlements = koinInject<SettlementRepository>()
    val auth = koinInject<AuthSession>()
    val me by auth.currentUserId.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val ids = groupIds.distinct().sorted()
    val records by remember(ids) {
        if (ids.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(ids.map { settlements.observeSettlements(GroupId(it)) }) { lists -> lists.flatMap { it.toList() } }
        }
    }.collectAsStateWithLifecycle(emptyList())
    val covered: Map<SettlementId, List<String>> by remember(ids) {
        if (ids.isEmpty()) {
            flowOf(emptyMap())
        } else {
            combine(ids.map { settlements.observeCoveredExpenseTitles(GroupId(it)) }) { maps ->
                maps.fold(emptyMap<SettlementId, List<String>>()) { acc, m -> acc + m }
            }
        }
    }.collectAsStateWithLifecycle(emptyMap())
    // A screenshot hangs off its group's proofs, so keep one per group.
    val proofsByGroup = ids.associateWith { gid -> key(gid) { rememberPaymentProofs(GroupId(gid), me) } }
    val viewer = me
    val mine =
        records
            .filter { (it.fromUserId == viewer || it.toUserId == viewer) && include(it) }
            .sortedByDescending { it.settledAt }
    val groupOf = mine.associate { it.id.value to it.groupId.value }
    val currencyOf = mine.associate { it.id.value to it.paymentCurrency }
    val list =
        mine.map { s ->
            val base =
                paymentUi(s, viewer, s.paymentAmountSubunits, covered[s.id]?.size ?: 1) { id ->
                    if (id == null) {
                        "Someone"
                    } else if (id == viewer) {
                        "You"
                    } else {
                        nameOf(id)
                    }
                }.copy(currency = s.paymentCurrency)
            val where = groupLabel?.invoke(s.groupId.value)
            val ui =
                if (where ==
                    null
                ) {
                    base
                } else {
                    base.copy(dateLabel = listOf(base.dateLabel, where).filter { it.isNotBlank() }.joinToString(" · "))
                }
            proofsByGroup[s.groupId.value]?.decorate(ui) ?: ui
        }
    return ViewerPayments(
        list = list,
        preview = { p, amount -> paymentPreview(settlements, p.id, amount, currencyOf[p.id] ?: p.currency, scopeExpenseId = null) },
        save = { p, amount -> savePaymentEdit(settlements, p.id, amount, viewer, scopeExpenseId = null) },
        remove = { p -> scope.launch { settlements.voidSettlement(SettlementId(p.id), viewer) } },
        addProof = { p -> proofsByGroup[groupOf[p.id]]?.let { proofs -> scope.launch { proofs.pickAndAttach(p.chainId) } } },
        removeProof = { p ->
            val proofs = proofsByGroup[groupOf[p.id]]
            val proofId = p.proofId
            if (proofs != null && proofId != null) scope.launch { proofs.remove(proofId) }
        },
    )
}
