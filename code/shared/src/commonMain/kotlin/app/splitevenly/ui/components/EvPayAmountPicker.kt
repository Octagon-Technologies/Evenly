package app.splitevenly.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.theme.EvenlyTheme

private const val ALL = "All of it"
private const val PART = "Part of it"

/** "40.00" for an editable field; no symbol, no thousands separator. */
fun plainAmount(subunits: Long): String = "${subunits / 100}.${(subunits % 100).toString().padStart(2, '0')}"

/**
 * How much is being paid, when [fullSubunits] is owed: the amount field ("of KES 656.25" at its end) over an
 * "All of it" / "Part of it" toggle, as the web's Pay sheet (`web/src/screens/PaySheet.svelte`). The field is
 * always editable; the toggle is for people who don't realise that. "Part of it" focuses the field with the
 * amount selected so typing replaces it, "All of it" puts the full amount back, and typing anything but the
 * full amount flips the toggle to "Part of it". Text stays in caller state, as [EvAmountInput].
 */
@Composable
fun EvPayAmountPicker(
    text: String,
    onTextChange: (String) -> Unit,
    fullSubunits: Long,
    currency: String,
    modifier: Modifier = Modifier,
    amountFontSize: TextUnit = 26.sp,
    helper: String? = null,
    helperColor: Color = EvenlyTheme.colors.ink3,
) {
    val focus = remember { FocusRequester() }
    var askedForPart by remember { mutableStateOf(false) }
    var focusTick by remember { mutableIntStateOf(0) }
    val entered = amountTextToSubunits(text)
    val isFull = entered == fullSubunits
    // Picking "Part of it" keeps it picked even before anything is typed, so the field can still read the full amount.
    val part = askedForPart || !isFull
    LaunchedEffect(focusTick) {
        // The segment's tap clears focus first, so ask after it has.
        if (focusTick > 0) focus.requestFocus()
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        EvAmountInput(
            text = text,
            onTextChange = { next ->
                onTextChange(next)
                askedForPart = amountTextToSubunits(next) != fullSubunits
            },
            currency = currency,
            amountFontSize = amountFontSize,
            helper = helper,
            helperColor = helperColor,
            ofLabel = "of ${moneySubunits(fullSubunits, currency)}",
            focusRequester = focus,
        )
        EvSegmented(
            options = listOf(ALL, PART),
            // More than is owed (allowed on a person's settle-up) is neither all nor part of it.
            selected = if (entered > fullSubunits) null else if (part) PART else ALL,
            onSelect = { opt ->
                if (opt == ALL) {
                    askedForPart = false
                    onTextChange(plainAmount(fullSubunits))
                } else {
                    askedForPart = true
                    focusTick++
                }
            },
        )
    }
}
