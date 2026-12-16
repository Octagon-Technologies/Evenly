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
import app.splitevenly.domain.settlement.RecordedPayment
import app.splitevenly.domain.settlement.ScopedPayment
import app.splitevenly.domain.settlement.SettlementRecord
import app.splitevenly.domain.settlement.recordedPayments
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
 * Every live payment the viewer made or received that touched [inScope], newest first, each with the same
 * action sheet and edit sheet as the settle screen. Payments between two other people are never listed (O7):
 * they can't be changed from here, and a list where most rows do nothing reads as broken.
 *
 * A netted payment is several ledger rows and always shows as one ([RecordedPayment]), so [groupIds] must
 * name every group it could reach, not only the ones in the filter. [withPeople] keeps one person's payments.
 * [showGroup] adds the group after the date, for a list that spans several.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberViewerPayments(
    groupIds: List<String>,
    nameOf: (UserId) -> String,
    groupName: (String) -> String? = { null },
    inScope: (groupId: String) -> Boolean = { true },
    withPeople: Set<String>? = null,
    showGroup: Boolean = false,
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
    val groupOfChain = records.associate { it.chainId to it.groupId.value }

    fun withProof(
        ui: PaymentUi,
        rows: List<SettlementRecord>,
    ): PaymentUi {
        val onRow = rows.map { r -> proofsByGroup[r.groupId.value]?.decorate(ui.copy(chainId = r.chainId)) ?: ui }
        return onRow.firstOrNull { it.hasProof || it.proofFailed } ?: onRow.firstOrNull { it.chainId == ui.chainId } ?: ui
    }

    fun uiFor(
        payment: RecordedPayment,
        scoped: ScopedPayment,
        shownRows: List<SettlementRecord>,
    ): PaymentUi {
        val base =
            paymentUi(payment.primary, viewer, scoped.amountSubunits, shownRows.sumOf { covered[it.id]?.size ?: 1 }) { id ->
                when (id) {
                    null -> "Someone"
                    viewer -> "You"
                    else -> nameOf(id)
                }
            }
        val where = if (showGroup) shownRows.mapNotNull { groupName(it.groupId.value) }.distinct().joinToString(", ") else ""
        val (title, note) = cancelOutText(scoped, payment.primary.paymentCurrency, groupName)
        return withProof(
            base.copy(
                currency = payment.primary.paymentCurrency,
                totalSubunits = scoped.amountSubunits,
                // Money back the other way is not part of what was paid, so neither is its extra.
                extraSubunits =
                    shownRows.filter { it.fromUserId == payment.primary.fromUserId }.sumOf { it.extraSubunits }.coerceAtMost(scoped.amountSubunits),
                dateLabel = listOf(base.dateLabel, where).filter { it.isNotBlank() }.joinToString(" · "),
                titleOverride = title,
                cancelNote = note,
            ),
            payment.rows,
        )
    }
    val list =
        recordedPayments(records, viewer?.value.orEmpty())
            .filter { p -> withPeople == null || p.rows.any { it.fromUserId.value in withPeople || it.toUserId.value in withPeople } }
            .mapNotNull { p ->
                val scoped = p.within(inScope) ?: return@mapNotNull null
                val here = p.rows.filter { inScope(it.groupId.value) }
                val ui = uiFor(p, scoped, here)
                // The sheets act on the whole payment, so they have to say the whole amount.
                if (here.size == p.rows.size) ui else ui.copy(whole = p.within { true }?.let { uiFor(p, it, p.rows) })
            }
    return ViewerPayments(
        list = list,
        preview = { p, amount -> paymentPreview(settlements, p.id, amount, p.currency, scopeExpenseId = null, viewer = viewer) },
        save = { p, amount -> savePaymentEdit(settlements, p.id, amount, viewer, scopeExpenseId = null) },
        remove = { p -> scope.launch { settlements.voidSettlement(SettlementId(p.id), viewer) } },
        addProof = { p -> proofsByGroup[groupOfChain[p.chainId]]?.let { proofs -> scope.launch { proofs.pickAndAttach(p.chainId) } } },
        removeProof = { p ->
            val proofs = proofsByGroup[groupOfChain[p.chainId]]
            val proofId = p.proofId
            if (proofs != null && proofId != null) scope.launch { proofs.remove(proofId) }
        },
    )
}
