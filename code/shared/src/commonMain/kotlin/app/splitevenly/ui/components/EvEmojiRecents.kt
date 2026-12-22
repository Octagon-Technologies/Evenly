package app.splitevenly.ui.components

/**
 * The four fixed Recently used slots on a brand-new install, left to right.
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

/**
 * Choices made during one create or edit session. Keep the selection separate from the saved
 * deck, so showing an existing group emoji or opening the catalog is not recorded as a tap.
 * Replaying picks also preserves the user's choices if the saved deck arrives asynchronously.
 */
data class EmojiDraft(val picks: List<String> = emptyList()) {
    fun selection(initial: String): String = picks.lastOrNull() ?: initial

    fun select(emoji: String): EmojiDraft = copy(picks = picks + emoji)

    fun deckFrom(saved: EmojiDeck): EmojiDeck = picks.fold(saved) { deck, emoji -> deck.use(emoji) }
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


/**
 * One emoji keyboard grapheme, within the group icon's 24 UTF-16 unit limit. Keep the original
 * glyph intact, including flags, skin tones, keycaps, variation selectors and joined sequences.
 * Parse code points explicitly so the same validation runs on Android and Kotlin/Native.
 */
fun isSingleEmoji(text: String): Boolean {
    if (text.isEmpty() || text.length > 24) return false
    val points = mutableListOf<Int>()
    var offset = 0
    while (offset < text.length) {
        val first = text[offset++]
        if (first.isHighSurrogate()) {
            if (offset >= text.length || !text[offset].isLowSurrogate()) return false
            points += 0x10000 + ((first.code - 0xD800) shl 10) + (text[offset++].code - 0xDC00)
        } else {
            if (first.isLowSurrogate()) return false
            points += first.code
        }
    }

    val first = points.first()
    if (first in 0x1F1E6..0x1F1FF) {
        return points.size == 2 && points[1] in 0x1F1E6..0x1F1FF
    }
    if (first == 0x23 || first == 0x2A || first in 0x30..0x39) {
        return points.drop(1) == listOf(0x20E3) || points.drop(1) == listOf(0xFE0F, 0x20E3)
    }
    // Subdivision flags are a black flag followed by lowercase tag letters/digits and a cancel tag.
    if (first == 0x1F3F4 && points.getOrElse(1) { -1 } in 0xE0020..0xE007E) {
        return points.size >= 3 && points.last() == 0xE007F &&
            points.subList(1, points.lastIndex).all { it in 0xE0061..0xE007A || it in 0xE0030..0xE0039 }
    }

    var index = 0
    while (index < points.size) {
        val base = points[index++]
        if (!isEmojiBase(base)) return false
        if (points.getOrNull(index) == 0xFE0F) index++
        if (points.getOrElse(index) { -1 } in 0x1F3FB..0x1F3FF) {
            if (!isEmojiModifierBase(base)) return false
            index++
        }
        if (index == points.size) return true
        // Only a joiner may connect two emoji components into a single grapheme.
        if (points[index++] != 0x200D || index == points.size) return false
    }
    return false
}

// Unicode Emoji and Emoji_Modifier_Base properties (Unicode 16.0).
// Exclude keycap bases, regional indicators and standalone skin tones from the generic base case.
private fun isEmojiBase(codePoint: Int): Boolean = when (codePoint) {
    0xA9, 0xAE, 0x203C, 0x2049, 0x2122, 0x2139,
    in 0x2194..0x2199, in 0x21A9..0x21AA, in 0x231A..0x231B, 0x2328, 0x23CF, in 0x23E9..0x23F3,
    in 0x23F8..0x23FA, 0x24C2, in 0x25AA..0x25AB, 0x25B6, 0x25C0, in 0x25FB..0x25FE,
    in 0x2600..0x2604, 0x260E, 0x2611, in 0x2614..0x2615, 0x2618, 0x261D,
    0x2620, in 0x2622..0x2623, 0x2626, 0x262A, in 0x262E..0x262F, in 0x2638..0x263A,
    0x2640, 0x2642, in 0x2648..0x2653, in 0x265F..0x2660, 0x2663, in 0x2665..0x2666,
    0x2668, 0x267B, in 0x267E..0x267F, in 0x2692..0x2697, 0x2699, in 0x269B..0x269C,
    in 0x26A0..0x26A1, 0x26A7, in 0x26AA..0x26AB, in 0x26B0..0x26B1, in 0x26BD..0x26BE, in 0x26C4..0x26C5,
    0x26C8, in 0x26CE..0x26CF, 0x26D1, in 0x26D3..0x26D4, in 0x26E9..0x26EA, in 0x26F0..0x26F5,
    in 0x26F7..0x26FA, 0x26FD, 0x2702, 0x2705, in 0x2708..0x270D, 0x270F,
    0x2712, 0x2714, 0x2716, 0x271D, 0x2721, 0x2728,
    in 0x2733..0x2734, 0x2744, 0x2747, 0x274C, 0x274E, in 0x2753..0x2755,
    0x2757, in 0x2763..0x2764, in 0x2795..0x2797, 0x27A1, 0x27B0, 0x27BF,
    in 0x2934..0x2935, in 0x2B05..0x2B07, in 0x2B1B..0x2B1C, 0x2B50, 0x2B55, 0x3030,
    0x303D, 0x3297, 0x3299, 0x1F004, 0x1F0CF, in 0x1F170..0x1F171,
    in 0x1F17E..0x1F17F, 0x1F18E, in 0x1F191..0x1F19A, in 0x1F201..0x1F202, 0x1F21A, 0x1F22F,
    in 0x1F232..0x1F23A, in 0x1F250..0x1F251, in 0x1F300..0x1F321, in 0x1F324..0x1F393, in 0x1F396..0x1F397, in 0x1F399..0x1F39B,
    in 0x1F39E..0x1F3F0, in 0x1F3F3..0x1F3F5, in 0x1F3F7..0x1F3FA, in 0x1F400..0x1F4FD, in 0x1F4FF..0x1F53D, in 0x1F549..0x1F54E,
    in 0x1F550..0x1F567, in 0x1F56F..0x1F570, in 0x1F573..0x1F57A, 0x1F587, in 0x1F58A..0x1F58D, 0x1F590,
    in 0x1F595..0x1F596, in 0x1F5A4..0x1F5A5, 0x1F5A8, in 0x1F5B1..0x1F5B2, 0x1F5BC, in 0x1F5C2..0x1F5C4,
    in 0x1F5D1..0x1F5D3, in 0x1F5DC..0x1F5DE, 0x1F5E1, 0x1F5E3, 0x1F5E8, 0x1F5EF,
    0x1F5F3, in 0x1F5FA..0x1F64F, in 0x1F680..0x1F6C5, in 0x1F6CB..0x1F6D2, in 0x1F6D5..0x1F6D7, in 0x1F6DC..0x1F6E5,
    0x1F6E9, in 0x1F6EB..0x1F6EC, 0x1F6F0, in 0x1F6F3..0x1F6FC, in 0x1F7E0..0x1F7EB, 0x1F7F0,
    in 0x1F90C..0x1F93A, in 0x1F93C..0x1F945, in 0x1F947..0x1F9FF, in 0x1FA70..0x1FA7C, in 0x1FA80..0x1FA89, in 0x1FA8F..0x1FAC6,
    in 0x1FACE..0x1FADC, in 0x1FADF..0x1FAE9, in 0x1FAF0..0x1FAF8 -> true
    else -> false
}

private fun isEmojiModifierBase(codePoint: Int): Boolean = when (codePoint) {
    0x261D, 0x26F9, in 0x270A..0x270D, 0x1F385, in 0x1F3C2..0x1F3C4, 0x1F3C7,
    in 0x1F3CA..0x1F3CC, in 0x1F442..0x1F443, in 0x1F446..0x1F450, in 0x1F466..0x1F478, 0x1F47C, in 0x1F481..0x1F483,
    in 0x1F485..0x1F487, 0x1F48F, 0x1F491, 0x1F4AA, in 0x1F574..0x1F575, 0x1F57A,
    0x1F590, in 0x1F595..0x1F596, in 0x1F645..0x1F647, in 0x1F64B..0x1F64F, 0x1F6A3, in 0x1F6B4..0x1F6B6,
    0x1F6C0, 0x1F6CC, 0x1F90C, 0x1F90F, in 0x1F918..0x1F91F, 0x1F926,
    in 0x1F930..0x1F939, in 0x1F93C..0x1F93E, 0x1F977, in 0x1F9B5..0x1F9B6, in 0x1F9B8..0x1F9B9, 0x1F9BB,
    in 0x1F9CD..0x1F9CF, in 0x1F9D1..0x1F9DD, in 0x1FAC3..0x1FAC5, in 0x1FAF0..0x1FAF8 -> true
    else -> false
}
