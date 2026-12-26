package app.splitevenly.ui.screen.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.splitevenly.domain.fx.CurrencyInfo
import app.splitevenly.domain.fx.FxCurrencyDefaults
import app.splitevenly.ui.components.EvButton
import app.splitevenly.ui.components.EvCurrencyPickerModal
import app.splitevenly.ui.components.EmojiDeck
import app.splitevenly.ui.components.EmojiDraft
import app.splitevenly.ui.components.EvEmojiDefaultDeck
import app.splitevenly.ui.components.EvEmojiPicker
import app.splitevenly.ui.components.EvField
import app.splitevenly.ui.components.EvGroupNameAndEmoji
import app.splitevenly.ui.components.EvIconButton
import app.splitevenly.ui.components.EvSelectField
import app.splitevenly.ui.components.EvTopBar
import app.splitevenly.ui.components.icon.EvIcon
import app.splitevenly.ui.components.icon.EvIcons
import app.splitevenly.ui.theme.EvenlyTheme

/**
 * 5 · New group — a real full-screen destination, not a sheet. It used to render over a dimmed
 * scrim with tap-outside-to-dismiss as the only way out; a tester couldn't tell it was dismissible
 * and got stuck. A back arrow in a normal top bar removes that ambiguity entirely.
 */
@Composable
fun NewGroupSheet(
    onDismiss: () -> Unit = {},
    currencies: List<CurrencyInfo> = FxCurrencyDefaults.fallback,
    initialCurrency: String = "USD",
    onCreate: (name: String, emoji: String, baseCurrency: String, emojiDraft: EmojiDraft) -> Unit = { _, _, _, _ -> },
    recentEmojis: EmojiDeck = EvEmojiDefaultDeck,
) {
    val c = EvenlyTheme.colors
    // The deck loads asynchronously, so an untouched choice follows its newest emoji and a picked one sticks.
    var emojiDraft by remember { mutableStateOf(EmojiDraft()) }
    val sel = emojiDraft.selection(recentEmojis.useOrder.lastOrNull().orEmpty())
    var showEmojiPicker by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var showErrors by remember { mutableStateOf(false) }
    // The profile's currency arrives asynchronously, so an untouched field follows it and a picked one sticks.
    var picked by remember { mutableStateOf<String?>(null) }
    val currency = picked ?: initialCurrency
    var showCurrencyPicker by remember { mutableStateOf(false) }

    // systemBarsPadding insets top + bottom so the top bar clears the status-bar icons and the footer
    // button clears the nav bar; the page-colored background still fills behind both bars (no seam).
    Column(Modifier.fillMaxSize().background(c.page).systemBarsPadding().imePadding()) {
        EvTopBar(title = "New group", navIcon = { EvIconButton(EvIcons.Back, onClick = onDismiss) })
        Column(
            Modifier
                .fillMaxSize()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            EvGroupNameAndEmoji(
                name = name,
                onNameChange = { name = it },
                emoji = sel,
                onEmojiClick = { showEmojiPicker = true },
                placeholder = "e.g. Trip to Puerto Rico",
                error = "Give it a name".takeIf { showErrors && name.isBlank() },
            )
            EvField("Base currency") {
                val currencyLabel = currencies.firstOrNull { it.code == currency }?.name
                EvSelectField(
                    if (currencyLabel != null) "$currency ($currencyLabel)" else currency,
                    onClick = { showCurrencyPicker = true },
                    leading = { EvIcon(EvIcons.Globe, size = 18.dp, tint = c.ink2) },
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            EvButton("Create group", { if (name.isBlank()) showErrors = true else onCreate(name.trim(), sel, currency, emojiDraft) })
        }
    }

    if (showEmojiPicker) {
        EvEmojiPicker(
            name = name,
            selected = sel,
            recents = emojiDraft.deckFrom(recentEmojis),
            onSelect = { emojiDraft = emojiDraft.select(it) },
            onDismiss = { showEmojiPicker = false },
        )
    }

    if (showCurrencyPicker) {
        EvCurrencyPickerModal(
            title = "Base currency",
            currencies = currencies,
            selected = currency,
            onSelect = {
                picked = it
                showCurrencyPicker = false
            },
            onDismiss = { showCurrencyPicker = false },
        )
    }
}

@Preview
@Composable
private fun NewGroupPreview() {
    EvenlyTheme { NewGroupSheet() }
}
