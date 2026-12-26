package app.splitevenly.ui.screen.bill

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.EvCard
import app.splitevenly.ui.components.EvTextField
import app.splitevenly.ui.components.clickableClearingFocus
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.components.topHairline
import app.splitevenly.ui.theme.EvenlyTheme

/** Only a blank starter row opens automatically. Opening another line never commits a rounded price. */
@Composable
internal fun ReceiptItems(
    items: List<EditBillItemUi>,
    currency: String,
    onChange: (List<EditBillItemUi>) -> Unit,
    showErrors: Boolean,
    requirePrice: Boolean = false,
) {
    val c = EvenlyTheme.colors
    var open by remember { mutableStateOf(if (items.singleOrNull()?.isUntouched() == true) 0 else -1) }
    var focusNew by remember { mutableStateOf(false) }
    // A new line has no id, so rows are keyed here. Without it, removing an open row hands its closing
    // animation to the line below. Lists replaced from outside (a scan) fall back to position.
    var keys by remember { mutableStateOf(items.indices.toList()) }
    var nextKey by remember { mutableIntStateOf(items.size) }
    val rowKeys = if (keys.size == items.size) keys else items.indices.toList()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ItemsHeader(currency)
        if (items.isNotEmpty()) EvCard(Modifier.fillMaxWidth()) {
            items.forEachIndexed { index, item ->
                val hint = when {
                    item.isUntouched() || item.isComplete() -> null
                    item.label.isBlank() -> "This item needs a name"
                    requirePrice -> "Add a price"
                    else -> null
                }
                key(rowKeys[index]) {
                    ReceiptItemRow(
                        item = item,
                        currency = currency,
                        open = index == open,
                        hairline = index > 0 && index != open && index - 1 != open,
                        hint = hint,
                        showErrors = showErrors,
                        focusName = focusNew && index == open,
                        onToggle = {
                            focusNew = false
                            open = if (open == index) -1 else index
                        },
                        onChange = { updated -> onChange(items.toMutableList().also { it[index] = updated }) },
                        onRemove = {
                            open = -1
                            keys = rowKeys.filterIndexed { i, _ -> i != index }
                            onChange(items.filterIndexed { i, _ -> i != index })
                        },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .clickableClearingFocus {
                    focusNew = true
                    open = items.size
                    val fresh = maxOf(nextKey, (rowKeys.maxOrNull() ?: -1) + 1)
                    keys = rowKeys + fresh
                    nextKey = fresh + 1
                    onChange(items + editBillItemUi(null, "", 1, 0L))
                }.heightIn(min = 44.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EvIcon(EvIcons.Plus, size = 17.dp, tint = c.blueText)
            Text("Add an item", color = c.blueText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * The name and cost show once: as text while the row is closed, in their fields while it is open. They trade
 * places inside one slot so the arrow never moves.
 */
@Composable
private fun ReceiptItemRow(
    item: EditBillItemUi,
    currency: String,
    open: Boolean,
    hairline: Boolean,
    hint: String?,
    showErrors: Boolean,
    focusName: Boolean,
    onToggle: () -> Unit,
    onChange: (EditBillItemUi) -> Unit,
    onRemove: () -> Unit,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(16.dp)
    val outline by animateColorAsState(if (open) c.blue else Color.Transparent, tween(ROW_MS), label = "itemOutline")
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(ROW_MS), label = "itemArrow")
    val name = item.label.ifBlank { "Item" }
    Column(
        Modifier.fillMaxWidth()
            .then(if (hairline) Modifier.topHairline(c.border) else Modifier)
            .border(2.dp, outline, shape),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (open) Modifier else Modifier.clickableClearingFocus(onClick = onToggle))
                .heightIn(min = 54.dp).padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedContent(
                targetState = open,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    (fadeIn(tween(ROW_MS)) + slideInVertically(tween(ROW_MS)) { it / 6 }) togetherWith
                        (fadeOut(tween(ROW_MS / 2)) + slideOutVertically(tween(ROW_MS)) { -it / 6 }) using
                        SizeTransform(clip = false) { _, _ -> tween(ROW_MS) }
                },
                contentAlignment = Alignment.CenterStart,
                label = "itemHeader",
            ) { editing ->
                if (editing) ItemNameField(item, focusName, onChange) else ItemSummary(item, name, currency, hint, showErrors)
            }
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
                    .then(if (open) Modifier.clickableClearingFocus(onClick = onToggle) else Modifier)
                    .semantics { contentDescription = if (open) "Close $name" else "Edit $name" },
                contentAlignment = Alignment.Center,
            ) {
                EvIcon(EvIcons.ChevD, size = 20.dp, tint = c.ink2, modifier = Modifier.rotate(turn))
            }
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(ROW_MS)) + fadeIn(tween(ROW_MS)),
            exit = shrinkVertically(tween(ROW_MS)) + fadeOut(tween(ROW_MS / 2)),
        ) {
            ItemFields(item, currency, hint, showErrors, onChange, onRemove)
        }
    }
}

@Composable
private fun ItemSummary(item: EditBillItemUi, name: String, currency: String, hint: String?, showErrors: Boolean) {
    val c = EvenlyTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (item.quantity > 1) {
                val each = receiptEach(priceToSubunits(item.totalText), item.quantity, currency)
                Text("${item.quantity} at $each each", color = c.ink2, fontSize = 14.5.sp)
            }
            if (hint != null) Text(hint, color = if (showErrors) c.danger else c.ink2, fontSize = 13.5.sp)
        }
        ReceiptPriceText(receiptPrice(priceToSubunits(item.totalText), currency))
    }
}

@Composable
private fun ItemNameField(item: EditBillItemUi, focusName: Boolean, onChange: (EditBillItemUi) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusName) focus.requestFocus() }
    EvTextField(
        item.label, { onChange(item.copy(label = it)) },
        placeholder = "Item", modifier = Modifier.padding(vertical = 12.dp).focusRequester(focus), minHeight = 48.dp,
    )
}

@Composable
private fun ItemFields(
    item: EditBillItemUi,
    currency: String,
    hint: String?,
    showErrors: Boolean,
    onChange: (EditBillItemUi) -> Unit,
    onRemove: () -> Unit,
) {
    val c = EvenlyTheme.colors
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp)) {
        if (hint != null) {
            Text(hint, Modifier.padding(bottom = 10.dp), color = if (showErrors) c.danger else c.ink2, fontSize = 13.5.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("How many", Modifier.weight(1f), color = c.ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            QtyField(item.quantity) { onChange(item.withQuantity(it)) }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            val total = if (item.quantity == 1) "Total" else "Total for ${item.quantity}"
            val eachField: @Composable (Modifier) -> Unit = { modifier ->
                val each = receiptEach(priceToSubunits(item.totalText), item.quantity, currency)
                LabeledPriceField("Each", item.eachText, item.driver == PriceDriver.EACH, currency, modifier,
                    preview = each, onChange = { onChange(item.withEach(it)) })
            }
            val totalField: @Composable (Modifier) -> Unit = { modifier ->
                LabeledPriceField(total, item.totalText, item.driver == PriceDriver.TOTAL, currency, modifier,
                    onChange = { onChange(item.withTotal(it)) })
            }
            if (maxWidth < 252.dp * LocalDensity.current.fontScale) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    eachField(Modifier.fillMaxWidth())
                    totalField(Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                    eachField(Modifier.weight(1f))
                    totalField(Modifier.weight(1f))
                }
            }
        }
        Row(
            Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp).clip(RoundedCornerShape(10.dp))
                .clickableClearingFocus(onClick = onRemove).heightIn(min = 44.dp).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EvIcon(EvIcons.Trash, size = 17.dp, tint = c.danger)
            Text("Remove item", color = c.danger, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private const val ROW_MS = 240
