package app.splitevenly.ui.screen.expense

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.clickableClearingFocus
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.expense.GroupCategory
import app.splitevenly.domain.receipt.ReceiptSummary
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.EvSelectField
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.screen.group.CategoryCatalog
import app.splitevenly.ui.theme.EvenlyTheme

/** The add-expense editor's half-width Category picker row: the category's colored icon, or a tag icon. */
@Composable
internal fun CategorySelectField(
    selected: GroupCategory?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = EvenlyTheme.colors
    EvField("Category", modifier = modifier) {
        val shape = RoundedCornerShape(12.dp)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).border(1.dp, c.borderStrong, shape)
                .clickableClearingFocus(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CategoryIcon(selected, compact = true)
            Text(selected?.label ?: "Add category", Modifier.weight(1f), color = if (selected != null) c.ink else c.ink2, fontSize = 15.sp)
            EvIcon(EvIcons.ChevD, size = 16.dp, tint = c.ink3)
        }
    }
}

@Composable
internal fun CategoryIcon(category: GroupCategory?, compact: Boolean = false) {
    val c = EvenlyTheme.colors
    val tint = category?.let { Color(it.colorHex) } ?: c.blueText
    Box(
        Modifier.size(if (compact) 28.dp else 36.dp).clip(RoundedCornerShape(10.dp))
            .background(if (category == null) c.blueTint else tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        EvIcon(category?.let { CategoryCatalog.icon(it.iconToken) } ?: EvIcons.Tag, size = if (compact) 15.dp else 20.dp, tint = tint)
    }
}

/** What a receipt quick read fills in. Each field is null where the editor must leave its value alone. */
internal data class ReceiptFill(
    val title: String?,
    val amountText: String?,
    val currency: String?,
)

/**
 * Nothing the user typed is ever overwritten: the title fills only a blank title, and the amount (with its
 * currency, which only means anything beside that amount) fills only an empty amount box.
 */
internal fun receiptFill(
    summary: ReceiptSummary,
    suggestedTitle: String?,
    currentTitle: String,
    currentAmountSubunits: Long,
    currencyPicked: Boolean = false,
    amountEmpty: Boolean = currentAmountSubunits == 0L,
): ReceiptFill {
    val fillAmount = amountEmpty && summary.totalSubunits > 0
    return ReceiptFill(
        title = suggestedTitle?.takeIf { currentTitle.isBlank() && it.isNotBlank() },
        amountText = if (fillAmount) format2dp(summary.totalSubunits / 100.0) else null,
        currency = if (fillAmount && !currencyPicked) summary.currency else null,
    )
}
