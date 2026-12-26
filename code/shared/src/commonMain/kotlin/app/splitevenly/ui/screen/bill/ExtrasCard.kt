package app.splitevenly.ui.screen.bill

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.bringIntoViewOnFocus
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** Both editors use the same currency-aware price field for extras and item prices. */
@Composable
internal fun ExtrasCard(
    totalSubunits: Long,
    currencyCode: String,
    taxText: String,
    onTax: (String) -> Unit,
    gratuityText: String,
    onGratuity: (String) -> Unit,
    otherChargesText: String,
    onOtherCharges: (String) -> Unit,
    tipText: String,
    onTip: (String) -> Unit,
    discountText: String,
    onDiscount: (String) -> Unit,
) {
    val c = EvenlyTheme.colors
    var more by remember { mutableStateOf(false) }
    EvCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
            ExtraRow("Tax", taxText, onTax, currencyCode)
            ExtraRow("Tip", tipText, onTip, currencyCode, Modifier.topHairline(c.border))
            ExtraRow("Discount", discountText, onDiscount, currencyCode, Modifier.topHairline(c.border), deduction = true)
            // Existing and scanned charges are never hidden, even before opening the extra fields.
            if (more || gratuityText.isNotBlank() || otherChargesText.isNotBlank()) {
                ExtraRow("Gratuity", gratuityText, onGratuity, currencyCode, Modifier.topHairline(c.border))
                ExtraRow("Other charges", otherChargesText, onOtherCharges, currencyCode, Modifier.topHairline(c.border))
            } else {
                Text(
                    "Add gratuity or other charges",
                    Modifier.fillMaxWidth().topHairline(c.border).clickable { more = true }.padding(vertical = 12.dp),
                    color = c.blueText, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                )
            }
            Row(
                Modifier.fillMaxWidth().topHairline(c.border).padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Total", Modifier.weight(1f), color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                ReceiptPriceText("$currencyCode ${receiptPrice(totalSubunits, currencyCode)}", size = 17.sp)
            }
        }
    }
}

@Composable
private fun ExtraRow(
    label: String,
    text: String,
    onChange: (String) -> Unit,
    currency: String,
    modifier: Modifier = Modifier,
    deduction: Boolean = false,
) {
    val c = EvenlyTheme.colors
    BoxWithConstraints(modifier.fillMaxWidth().bringIntoViewOnFocus().padding(vertical = 8.dp)) {
        if (maxWidth < 230.dp * LocalDensity.current.fontScale) {
            Column {
                Text(label, Modifier.padding(bottom = 6.dp), color = c.ink, fontSize = 15.sp)
                PriceField(text, onChange, currency, label, deduction = deduction)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = c.ink, fontSize = 15.sp)
                PriceField(text, onChange, currency, label, Modifier.width(150.dp), deduction = deduction)
            }
        }
    }
}
