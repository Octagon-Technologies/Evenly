package app.splitevenly.ui.components

/**
 * The emojis a brand-new install shows in the picker row, left to right.
 *
 * The row is None + these + the catalog tile, and must stay one line on a 360dp phone inside a 20dp-padded
 * sheet (320dp). Four keeps it at six tiles; the owner chose which presets to cut, so change the count
 * only with them.
 */
val EvEmojiDefaults = listOf("🏝️", "🏠", "✈️", "🎉")

/**
 * The picker row's emojis: [slots] in the order they are drawn, and [useOrder] (the same emojis, least
 * recently used first) deciding which slot a new emoji takes over.
 *
 * Slots never reorder. Moving a used emoji to the end made the row reshuffle under the user's finger, so a
 * reuse only updates [useOrder] and a new emoji replaces the least recently used one in place.
 */
data class EmojiDeck(
    val slots: List<String>,
    val useOrder: List<String>,
)

val EvEmojiDefaultDeck = EmojiDeck(EvEmojiDefaults, EvEmojiDefaults)

/** Returns the deck after [emoji] is used. A blank [emoji] ("None") is not an emoji and changes nothing. */
fun EmojiDeck.use(emoji: String): EmojiDeck {
    if (emoji.isBlank()) return this
    if (emoji in slots) return copy(useOrder = useOrder.filterNot { it == emoji } + emoji)
    val victim = useOrder.first()
    return EmojiDeck(
        slots = slots.map { if (it == victim) emoji else it },
        useOrder = useOrder.drop(1) + emoji,
    )
}

private const val USE_ORDER_MARKER = "#use"

/** Serialized form for the device-local store: the slots, a marker line, then the use order. */
fun encodeRecentEmojis(deck: EmojiDeck): String = (deck.slots + USE_ORDER_MARKER + deck.useOrder).joinToString("\n")

/**
 * Inverse of [encodeRecentEmojis]; a missing or malformed value falls back to [EvEmojiDefaultDeck].
 *
 * A value with no marker is the older format, one list oldest first, which reads as slots and use order alike.
 */
fun decodeRecentEmojis(raw: String?): EmojiDeck {
    val lines = raw?.split("\n")?.filter { it.isNotBlank() }.orEmpty()
    val marker = lines.indexOf(USE_ORDER_MARKER)
    val slots = if (marker < 0) lines else lines.take(marker)
    val useOrder = if (marker < 0) lines else lines.drop(marker + 1)
    val valid =
        slots.size == EvEmojiDefaults.size &&
            slots.distinct().size == slots.size &&
            useOrder.size == slots.size &&
            useOrder.toSet() == slots.toSet()
    return if (valid) EmojiDeck(slots, useOrder) else EvEmojiDefaultDeck
}
