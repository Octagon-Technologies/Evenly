@file:Suppress("FunctionNaming") // Composables are PascalCase, as everywhere else in ui/.

package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.domain.settlement.HandleStage
import app.splitevenly.domain.settlement.HandleVerdict
import app.splitevenly.domain.settlement.PaymentApp
import app.splitevenly.domain.settlement.canonicalPaymentHandle
import app.splitevenly.domain.settlement.checkPaymentHandle
import app.splitevenly.domain.settlement.paymentAppName
import app.splitevenly.ui.components.ButtonVariant
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvParticipantChip
import app.splitevenly.ui.components.EvPaymentHandleInput
import app.splitevenly.ui.components.EvSheetScaffold
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.moneySubunits
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.launch

/** Chip order. Matches EvPaymentHandleFields so the apps sit in the same place everywhere. */
private val AskOrder = listOf(PaymentApp.VENMO, PaymentApp.CASH_APP, PaymentApp.ZELLE, PaymentApp.PAYPAL)

/**
 * The "let them pay you" sheet shown after the user saves a new expense and has no payment handle
 * (`design/payment-handle-preview-card-mockup.html`, option 2).
 *
 * The preview card shows where a friend lands after tapping Pay, with the typed handle in it, instead of
 * describing the feature. Zelle has no deep link (`DeepLinkBuilder`), so its card says the handle is
 * copied rather than promising an app that opens prefilled.
 */
@Composable
fun PaymentHandleAskSheet(
    ask: HandleAskUi,
    // True once saved; false keeps the sheet open with a retry message.
    onSave: suspend (app: PaymentApp, canonical: String) -> Boolean,
    onNeverAgain: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = EvenlyTheme.colors
    var app by remember { mutableStateOf(PaymentApp.VENMO) }
    // Kept per app, so flicking between chips never throws away what was typed.
    var values by remember { mutableStateOf(emptyMap<PaymentApp, String>()) }
    var checked by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val canonical = values[app].orEmpty()
    val money = { subunits: Long -> moneySubunits(subunits, ask.currency) }
    val first = ask.previewDebtor

    EvSheetScaffold(onDismiss = onDismiss, dimBackground = true, dismissRequested = closing) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(c.settledTint), contentAlignment = Alignment.Center) {
                EvIcon(EvIcons.Check, size = 20.dp, tint = c.settled)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "${ask.expenseTitle} saved",
                    color = c.ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                handleAskSummary(ask, money)?.let { Text(it, color = c.ink2, fontSize = 14.5.sp, lineHeight = 20.sp) }
            }
        }

        Text(
            if (first == null) "Let friends pay you in one tap" else "Let them pay you in one tap",
            color = c.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 18.dp, bottom = 10.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AskOrder.forEach { option ->
                EvParticipantChip(
                    paymentAppName(option),
                    selected = option == app,
                    // A fresh app starts quiet: the last app's "add it first" error doesn't follow the switch.
                    onClick = {
                        app = option
                        checked = false
                    },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        EvPaymentHandleInput(
            app = app,
            canonical = canonical,
            showErrors = checked,
            onChange = { typed -> values = values + (app to canonicalPaymentHandle(app, typed)) },
            onMoveTo = { target, moved ->
                values = values + (app to "") + (target to moved)
                app = target
            },
            showLabel = false,
        )
        if (checked && canonical.isBlank()) {
            Text(
                "Add your ${paymentAppName(app)} ${if (app == PaymentApp.ZELLE) "email or number" else "username"} first.",
                color = c.danger,
                fontSize = 13.5.sp,
                modifier = Modifier.padding(top = 6.dp, start = 2.dp),
            )
        }

        LandingPreview(app, canonical, first?.name ?: "A friend", first?.let { money(it.owedSubunits) })

        Spacer(Modifier.height(16.dp))
        EvButton(
            "Add ${paymentAppName(app)}",
            onClick = {
                // Live and validated on tap (ui/AGENTS.md): an empty or invalid handle says what is missing.
                checked = true
                val verdict = checkPaymentHandle(app, canonical, HandleStage.SETTLED)
                if (canonical.isNotBlank() && verdict !is HandleVerdict.Invalid) {
                    scope.launch {
                        saveFailed = !onSave(app, canonical)
                        if (!saveFailed) closing = true
                    }
                }
            },
        )
        if (saveFailed) {
            Text(
                "Couldn't save your ${paymentAppName(app)}. Try again.",
                color = c.danger,
                fontSize = 13.5.sp,
                modifier = Modifier.padding(top = 8.dp, start = 2.dp),
            )
        }
        // Uneven on purpose: at equal widths "Never show again" wraps on a phone.
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EvButton(
                "Dismiss",
                onClick = { closing = true },
                modifier = Modifier.weight(3f),
                variant = ButtonVariant.Secondary,
                fillMaxWidth = false,
            )
            EvButton(
                "Never show again",
                onClick = {
                    onNeverAgain()
                    closing = true
                },
                modifier = Modifier.weight(5f),
                variant = ButtonVariant.Secondary,
                fillMaxWidth = false,
            )
        }
    }
}

/** Where the friend lands after tapping Pay: the payment app's "paying you" row, or Zelle's copied handle. */
@Composable
private fun LandingPreview(
    app: PaymentApp,
    canonical: String,
    friend: String,
    // Null when nobody owes the user yet.
    amount: String?,
) {
    val c = EvenlyTheme.colors
    val zelle = app == PaymentApp.ZELLE
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(shape)
            .border(1.dp, c.border, shape),
    ) {
        Text(
            if (zelle) {
                "$friend taps Pay and this is copied for their bank app:"
            } else {
                "$friend taps Pay and lands here:"
            },
            color = c.ink2,
            fontSize = 14.sp,
            modifier = Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 12.dp, vertical = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)).background(c.blueTint),
                contentAlignment = Alignment.Center,
            ) {
                EvIcon(if (zelle) EvIcons.Copy else EvIcons.Wallet, size = 18.dp, tint = c.blueText)
            }
            Column(Modifier.weight(1f)) {
                Text(if (zelle) "Send to" else "Paying", color = c.ink3, fontSize = 12.5.sp)
                if (canonical.isBlank()) {
                    Text(
                        if (zelle) "your email or number" else "your username",
                        color = c.ink3,
                        fontSize = 15.sp,
                        fontStyle = FontStyle.Italic,
                    )
                } else {
                    Text(
                        canonical,
                        color = c.ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            amount?.let { Text(it, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Preview
@Composable
private fun PaymentHandleAskSheetPreview() {
    EvenlyTheme {
        PaymentHandleAskSheet(
            ask =
                HandleAskUi(
                    "Groceries",
                    "USD",
                    listOf(HandleAskDebtor("Maya", 3200), HandleAskDebtor("Jo", 3200), HandleAskDebtor("Sam", 3200)),
                ),
            onSave = { _, _ -> true },
            onNeverAgain = {},
            onDismiss = {},
        )
    }
}
