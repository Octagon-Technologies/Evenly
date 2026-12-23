package app.splitevenly.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import app.splitevenly.platform.SecureStorage
import app.splitevenly.ui.components.EmojiDeck
import app.splitevenly.ui.components.EmojiDraft
import app.splitevenly.ui.components.EvEmojiDefaultDeck
import app.splitevenly.ui.components.decodeRecentEmojis
import app.splitevenly.ui.components.encodeRecentEmojis

/**
 * Device-local deck behind the group emoji picker row. Not synced: it is this phone's habit, not group data,
 * and a sign-out (which clears [SecureStorage]) resetting it to the defaults is acceptable.
 */
const val RECENT_EMOJIS_KEY = "recent_group_emojis"

/** The saved deck, starting from the defaults until the store answers. */
@Composable
fun rememberRecentEmojis(storage: SecureStorage): MutableState<EmojiDeck> {
    val deck = remember(storage) { mutableStateOf(EvEmojiDefaultDeck) }
    LaunchedEffect(storage) { deck.value = decodeRecentEmojis(storage.getString(RECENT_EMOJIS_KEY)) }
    return deck
}

/** Replay every explicit choice after saving the group, against the latest device-local deck. */
suspend fun SecureStorage.recordRecentEmojis(draft: EmojiDraft): EmojiDeck {
    val deck = decodeRecentEmojis(getString(RECENT_EMOJIS_KEY))
    val next = draft.deckFrom(deck)
    if (next != deck) putString(RECENT_EMOJIS_KEY, encodeRecentEmojis(next))
    return next
}
