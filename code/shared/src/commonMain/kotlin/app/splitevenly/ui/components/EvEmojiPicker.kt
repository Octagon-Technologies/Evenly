package app.splitevenly.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme
import kotlinx.coroutines.launch

/** Shared name field and emoji entry point. The picker itself is hosted outside the form's scroller. */
@Composable
internal fun EvGroupNameAndEmoji(
    name: String,
    onNameChange: (String) -> Unit,
    emoji: String,
    onEmojiClick: () -> Unit,
    placeholder: String = "Group name",
    /** What is wrong with the name, shown under the field. */
    error: String? = null,
) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(16.dp)
    val focus = LocalFocusManager.current
    val press = remember { MutableInteractionSource() }
    EvField("Name and emoji") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The badge is a sibling of the bordered tile, not its child: a border paints over its content, so a
            // badge inside it had the tile's line drawn across it.
            Box(
                Modifier.size(64.dp)
                    .clickable(interactionSource = press, indication = null, role = Role.Button) {
                        focus.clearFocus()
                        onEmojiClick()
                    }
                    .semantics { contentDescription = "Change group emoji" },
            ) {
                Box(
                    Modifier.matchParentSize().clip(shape).background(c.surface).border(1.dp, c.border, shape)
                        .indication(press, LocalIndication.current)
                        // Wide emoji lean away from the badge corner instead of running under it.
                        .padding(end = 6.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = emoji,
                        transitionSpec = {
                            (scaleIn(initialScale = 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut())
                        },
                        label = "groupEmoji",
                    ) { displayedEmoji ->
                        Text(
                            groupIconLabel(displayedEmoji, name).ifEmpty { "Aa" },
                            fontSize = if (displayedEmoji.isBlank()) 22.sp else 29.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (displayedEmoji.isBlank()) c.ink2 else c.ink,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomEnd).offset(x = 7.dp, y = 7.dp).size(31.dp)
                        .background(c.page, CircleShape).padding(1.5.dp).background(c.blue, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    EvIcon(EvIcons.Edit, size = 16.dp, tint = Color.White)
                }
            }
            EvTextField(name, onNameChange, modifier = Modifier.weight(1f), placeholder = placeholder, minHeight = 64.dp, isError = error != null)
        }
        error?.let { Text(it, color = c.danger, fontSize = 12.sp) }
    }
}

/** Tap to apply, or dismiss to leave the draft unchanged. Both pages live in the same sheet. */
@Composable
fun EvEmojiPicker(
    name: String,
    selected: String,
    recents: EmojiDeck,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var typing by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val chipScroll = rememberScrollState()
    val close = {
        focus.clearFocus()
        keyboard?.hide()
        closing = true
    }
    val pick: (String) -> Unit = { emoji ->
        if (!closing) {
            onSelect(emoji)
            close()
        }
    }
    EvSheetScaffold(onDismiss = onDismiss, dimBackground = true, dismissRequested = closing) {
        Column(Modifier.fillMaxHeight(0.88f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (typing) {
                    EvIconButton(EvIcons.Back, onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        typing = false
                    }, modifier = Modifier.semantics { contentDescription = "Back" })
                }
                Text(
                    if (typing) "Your own emoji" else "Group emoji",
                    style = EvenlyTheme.text.sheetTitle,
                    modifier = Modifier.weight(1f),
                )
                EvIconButton(EvIcons.Close, onClick = close, modifier = Modifier.semantics { contentDescription = "Close" })
            }
            if (typing) {
                EvEmojiTypeField(pick, Modifier.weight(1f))
            } else {
                NoneTile(name, selected.isEmpty(), onPick = { pick("") })
                val categories = listOf("Recent") + EvEmojiCatalog.map { it.label }
                val activeIndex = listState.firstVisibleItemIndex.coerceIn(categories.indices)
                val scope = rememberCoroutineScope()
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(chipScroll).selectableGroup().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    categories.forEachIndexed { index, label ->
                        EmojiCategoryChip(label, activeIndex == index) {
                            scope.launch { listState.scrollToItem(index) }
                        }
                    }
                }
                BoxWithConstraints(Modifier.weight(1f)) {
                    val viewportHeight = maxHeight
                    LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
                        item {
                            EmojiSection("Recently used") {
                                EmojiGrid(recents.slots, selected, onPick = pick, onOwn = { typing = true })
                            }
                        }
                        EvEmojiCatalog.forEachIndexed { index, category ->
                            item {
                                val last = index == EvEmojiCatalog.lastIndex
                                // The last heading can reach the top even on a tall phone.
                                Column(if (last) Modifier.heightIn(min = viewportHeight) else Modifier) {
                                    EmojiSection(category.label) {
                                        EmojiGrid(category.emojis, selected, pick)
                                    }
                                    if (last) {
                                        Text(
                                            "Not here? Type your own",
                                            color = EvenlyTheme.colors.blueText,
                                            textAlign = TextAlign.Center,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 15.sp,
                                            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { typing = true }
                                                .padding(vertical = 14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoneTile(name: String, selected: Boolean, onPick: () -> Unit) {
    val c = EvenlyTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (selected) c.blueTint else c.page)
            .border(1.dp, if (selected) c.blue else c.border, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onPick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(38.dp).background(c.surface, RoundedCornerShape(12.dp))
                .border(1.dp, c.border, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(groupIconLabel("", name).ifEmpty { "Aa" }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = c.ink2)
        }
        Column(Modifier.weight(1f)) {
            Text("None", style = EvenlyTheme.text.itemTitle)
            Text("Show the first letter of the name", style = EvenlyTheme.text.caption)
        }
        if (selected) EvIcon(EvIcons.Check, size = 20.dp, tint = c.blueText)
    }
}

@Composable
private fun EmojiCategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = EvenlyTheme.colors
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) requester.bringIntoView() }
    Box(
        Modifier.bringIntoViewRequester(requester).clip(CircleShape)
            .background(if (selected) c.blueTint else c.page)
            .border(1.dp, if (selected) c.blue else c.border, CircleShape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 40.dp).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 14.5.sp, color = if (selected) c.blueText else c.ink2, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun EmojiSection(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Text(label, style = EvenlyTheme.text.fieldLabel, modifier = Modifier.padding(vertical = 6.dp))
        content()
    }
}

@Composable
private fun EmojiGrid(
    emojis: List<String>,
    selected: String,
    onPick: (String) -> Unit,
    onOwn: (() -> Unit)? = null,
) {
    val c = EvenlyTheme.colors
    emojis.chunked(7).forEach { line ->
        Row(Modifier.fillMaxWidth()) {
            line.forEach { emoji ->
                val on = emoji == selected
                Box(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (on) c.blueTint else Color.Transparent)
                        .selectable(selected = on, role = Role.RadioButton, onClick = { onPick(emoji) }),
                    contentAlignment = Alignment.Center,
                ) {
                    if (onOwn != null) {
                        AnimatedContent(
                            targetState = emoji,
                            transitionSpec = {
                                (scaleIn(initialScale = 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut())
                            },
                            label = "recentEmoji",
                        ) { Text(it, fontSize = 24.sp) }
                    } else {
                        Text(emoji, fontSize = 24.sp)
                    }
                }
            }
            if (onOwn != null) {
                Box(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onOwn)
                        .semantics { contentDescription = "Type your own emoji" },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.matchParentSize().padding(3.dp)) {
                        drawRoundRect(
                            c.borderStrong,
                            cornerRadius = CornerRadius(10.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
                        )
                    }
                    EvIcon(EvIcons.Plus, size = 18.dp, tint = c.ink2)
                }
            }
            repeat(7 - line.size - if (onOwn != null) 1 else 0) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun EvEmojiTypeField(onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = EvenlyTheme.colors
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var input by remember { mutableStateOf(TextFieldValue()) }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp, horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicTextField(
            value = input,
            onValueChange = { new ->
                when {
                    new.composition != null -> input = new
                    isSingleEmoji(new.text) -> onPick(new.text)
                    else -> input = TextFieldValue()
                }
            },
            modifier = Modifier.size(84.dp).focusRequester(requester).claimsReturnKey(true)
                .semantics { contentDescription = "Your own emoji" },
            singleLine = true,
            textStyle = TextStyle(color = c.ink, fontSize = 44.sp, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(c.blue),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            decorationBox = { inner ->
                Box(
                    Modifier.size(84.dp).background(c.blueTint, RoundedCornerShape(20.dp))
                        .border(2.dp, c.blue, RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center,
                ) { inner() }
            },
        )
        Text(
            "Pick any emoji from your keyboard. It goes into Recently used.",
            style = EvenlyTheme.text.description,
            textAlign = TextAlign.Center,
        )
    }
    LaunchedEffect(Unit) {
        requester.requestFocus()
        keyboard?.show()
    }
}
