package app.splitevenly.ui.screen.settle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Which payment sheet is open over a payments list: the actions, the amount editor, or the screenshot. */
@Stable
class PaymentEditState internal constructor() {
    var action by mutableStateOf<PaymentUi?>(null)
    var editing by mutableStateOf<PaymentUi?>(null)
    var viewingProof by mutableStateOf<PaymentUi?>(null)

    val anyOpen: Boolean get() = action != null || editing != null || viewingProof != null
}

@Composable
fun rememberPaymentEditState(): PaymentEditState = remember { PaymentEditState() }

/**
 * The sheets behind a [PaymentListSection]: the same [PaymentActionSheet] → [PaymentEditSheet] path the
 * settle screen uses, so every payments list edits the same way. Render it last in a full-size `Box`,
 * outside any scrolling column (a sheet inside one is measured unbounded and throws on Native).
 */
@Composable
fun PaymentEditOverlays(
    state: PaymentEditState,
    currencyCode: String,
    preview: suspend (PaymentUi, Long) -> PaymentPreviewUi,
    onSave: suspend (PaymentUi, Long) -> String?,
    onRemove: (PaymentUi) -> Unit,
    onAddProof: (PaymentUi) -> Unit = {},
    onRemoveProof: (PaymentUi) -> Unit = {},
    onReportProof: ((PaymentUi) -> Unit)? = null,
) {
    val consent = rememberProofConsent()

    fun addProof(p: PaymentUi) = consent.ask { onAddProof(p) }

    fun currencyOf(p: PaymentUi) = p.currency.ifBlank { currencyCode }
    state.action?.let { p ->
        PaymentActionSheet(
            payment = p,
            currencyCode = currencyOf(p),
            onDismiss = { state.action = null },
            onChangeAmount = { state.editing = p },
            onRemove = { onRemove(p) },
            onOpenProof = { state.viewingProof = p },
            onAddProof = { addProof(p) },
        )
    }
    state.viewingProof?.let { p ->
        PaymentProofViewer(
            payment = p,
            currencyCode = currencyOf(p),
            onClose = { state.viewingProof = null },
            onReport = onReportProof?.let { report -> { report(p) } },
            onRemove =
                if (p.proofMine) {
                    (
                        {
                            state.viewingProof = null
                            onRemoveProof(p)
                        }
                    )
                } else {
                    null
                },
            onReplace =
                if (p.canEdit) {
                    (
                        {
                            state.viewingProof = null
                            addProof(p)
                        }
                    )
                } else {
                    null
                },
        )
    }
    state.editing?.let { p ->
        PaymentEditSheet(
            payment = p,
            currencyCode = currencyOf(p),
            onDismiss = { state.editing = null },
            preview = { amount -> preview(p, amount) },
            onSave = { amount -> onSave(p, amount) },
        )
    }
    ProofConsentHost(consent)
}
