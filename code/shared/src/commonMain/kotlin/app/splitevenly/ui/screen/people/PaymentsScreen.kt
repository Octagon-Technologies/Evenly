package app.splitevenly.ui.screen.people

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.people.PeopleScope
import app.splitevenly.domain.people.ScopeOption
import app.splitevenly.ui.components.EvEmptyState
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.StatusBarScrim
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.settle.PaymentEditOverlays
import app.splitevenly.ui.screen.settle.PaymentListSection
import app.splitevenly.ui.screen.settle.PaymentPreviewUi
import app.splitevenly.ui.screen.settle.PaymentUi
import app.splitevenly.ui.screen.settle.rememberPaymentEditState
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Every payment the viewer made or received in the filtered scope, newest first under one heading per month
 * (`design/brainstorm/unified-balances.html`, O7). Every row is the viewer's own, so every row says "Change".
 */
@Composable
fun PaymentsScreen(
    payments: List<PaymentUi>,
    scopeOptions: List<ScopeOption>,
    scope: PeopleScope,
    onSelectScope: (PeopleScope) -> Unit,
    onBack: () -> Unit,
    previewPayment: suspend (PaymentUi, Long) -> PaymentPreviewUi = { _, _ -> PaymentPreviewUi() },
    onSavePayment: suspend (PaymentUi, Long) -> String? = { _, _ -> null },
    onRemovePayment: (PaymentUi) -> Unit = {},
    onAddProof: (PaymentUi) -> Unit = {},
    onRemoveProof: (PaymentUi) -> Unit = {},
    onReportProof: ((PaymentUi) -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    val sheets = rememberPaymentEditState()
    val zone = TimeZone.currentSystemDefault()
    val byMonth =
        payments.groupBy {
            monthLabel(
                Instant
                    .fromEpochMilliseconds(it.settledAt)
                    .toLocalDateTime(zone)
                    .date
                    .toString(),
            )
        }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page)) {
            StatusBarScrim(c.page)
            EvTopBar(title = "Payments", navIcon = { EvIconButton(EvIcons.Back, onClick = onBack) }, showDivider = false)
            if (scopeOptions.size > 1) {
                PeopleScopeBar(scopeOptions, scope, onSelectScope, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp))
            }
            if (payments.isEmpty()) {
                EvEmptyState(
                    title = "No payments here",
                    text = "Payments you make or receive show up here.",
                    icon = EvIcons.Wallet,
                )
                return@Column
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(byMonth.entries.toList(), key = { it.key }) { (month, rows) ->
                    PaymentListSection(
                        rows,
                        currencyCode = rows.first().currency,
                        onOpen = { sheets.action = it },
                        onOpenProof = { sheets.viewingProof = it },
                        title = month,
                    )
                }
            }
        }
        PaymentEditOverlays(
            state = sheets,
            currencyCode = payments.firstOrNull()?.currency ?: "USD",
            preview = previewPayment,
            onSave = onSavePayment,
            onRemove = onRemovePayment,
            onAddProof = onAddProof,
            onRemoveProof = onRemoveProof,
            onReportProof = onReportProof,
        )
    }
}
