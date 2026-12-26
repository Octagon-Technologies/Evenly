package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.bringIntoViewOnFocus
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

@Composable
internal fun QtyField(value: Int, onChange: (Int) -> Unit) {
    val c = EvenlyTheme.colors
    var text by remember(value) { mutableStateOf(value.toString()) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StepBtn(EvIcons.Minus, enabled = value > 1, tint = if (value > 1) c.blueText else c.ink3) { onChange(value - 1) }
        BasicTextField(
            value = text,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(3)
                text = digits
                digits.toIntOrNull()?.takeIf { it > 0 }?.let(onChange)
            },
            singleLine = true,
            textStyle = TextStyle(color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(c.blue),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(46.dp).semantics { contentDescription = "Quantity" }
                .onFocusChanged { if (!it.isFocused) text = value.toString() },
        )
        StepBtn(EvIcons.Plus, enabled = true, tint = c.blueText) { onChange(value + 1) }
    }
}

@Composable
internal fun LabeledPriceField(
    label: String,
    text: String,
    active: Boolean,
    currency: String,
    modifier: Modifier,
    preview: String? = null,
    onChange: (String) -> Unit,
) {
    val c = EvenlyTheme.colors
    Column(modifier.bringIntoViewOnFocus(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = if (active) c.ink else c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
        PriceField(text, onChange, currency, label, active = active, preview = preview)
    }
}

/** Raw digits while typing, grouped receipt figures at rest. Focus alone never switches the driver. */
@Composable
internal fun PriceField(
    text: String,
    onChange: (String) -> Unit,
    currency: String,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    preview: String? = null,
    deduction: Boolean = false,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(12.dp)
    var focused by remember { mutableStateOf(false) }
    val amount = priceToSubunits(text)
    val formatted = preview ?: receiptPrice(amount, currency)
    val whole = wholeCurrency(currency) && '.' !in formatted
    val raw = if (whole && text.isNotEmpty()) formatted.replace(",", "") else text
    val value = if (focused || text.isEmpty()) raw else formatted
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val taken = deduction && amount > 0
        val signSpace = if (taken) DEDUCTION_SIGN_WIDTH.value + 8f else 0f
        val maxSp = (maxWidth.value - 24f - signSpace) / (0.63f * value.length.coerceAtLeast(4) * LocalDensity.current.fontScale)
        val size = maxSp.coerceIn(9f, 17f).sp
        BasicTextField(
            value = value,
            onValueChange = { incoming -> priceInput(incoming, whole)?.let(onChange) },
            singleLine = true,
            textStyle = TextStyle(
                color = if (taken) c.settled else c.ink, fontSize = size, textAlign = TextAlign.End, fontFamily = EvenlyTheme.monoFamily,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            ),
            cursorBrush = SolidColor(c.blue),
            keyboardOptions = KeyboardOptions(keyboardType = if (whole) KeyboardType.Number else KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = if (taken) "$label in $currency, taken off" else "$label in $currency" }
                .onFocusChanged { focused = it.isFocused },
            decorationBox = { inner ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(shape)
                        .background(if (active) c.blueTint else c.page)
                        .border(if (active) 2.dp else 1.dp, if (active) c.blue else c.borderStrong, shape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (taken) {
                        Box(
                            Modifier.padding(end = 8.dp).size(width = DEDUCTION_SIGN_WIDTH, height = 2.5.dp)
                                .background(c.settled, CircleShape),
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        if (value.isEmpty()) ReceiptPriceText(receiptPrice(0, currency), color = c.ink3, size = 16.sp)
                        inner()
                    }
                }
            },
        )
    }
}

@Composable
private fun StepBtn(
    icon: ImageVector,
    enabled: Boolean,
    tint: Color,
    onClick: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .size(44.dp)
            .semantics { contentDescription = if (icon == EvIcons.Plus) "More" else "Fewer" }
            .clip(shape)
            .border(1.dp, c.borderStrong, shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) { EvIcon(icon, size = 15.dp, tint = tint) }
}

private val DEDUCTION_SIGN_WIDTH = 16.dp
