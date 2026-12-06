package app.splitevenly.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class EvEmojiRecentsTest {
    private val deck = EmojiDeck(listOf("🏝️", "🏠", "✈️", "🎉"), listOf("🏝️", "🏠", "✈️", "🎉"))

    @Test
    fun newEmojiTakesTheLeastRecentlyUsedSlotInPlace() {
        val next = deck.use("🍕")
        assertEquals(listOf("🍕", "🏠", "✈️", "🎉"), next.slots)
        assertEquals(listOf("🏠", "✈️", "🎉", "🍕"), next.useOrder)
    }

    @Test
    fun reusingAnEmojiKeepsTheSlotsAndProtectsItFromEviction() {
        val reused = deck.use("🏝️")
        assertEquals(deck.slots, reused.slots)
        assertEquals(listOf("🏝️", "🍕", "✈️", "🎉"), reused.use("🍕").slots)
    }

    @Test
    fun noneLeavesTheDeckAlone() {
        assertEquals(deck, deck.use(""))
    }

    @Test
    fun encodingRoundTrips() {
        val next = deck.use("🏠").use("🍕")
        assertEquals(next, decodeRecentEmojis(encodeRecentEmojis(next)))
    }

    @Test
    fun theOlderSingleListFormatStillReads() {
        val old = listOf("🏠", "✈️", "🎉", "🍕")
        assertEquals(EmojiDeck(old, old), decodeRecentEmojis(old.joinToString("\n")))
    }

    @Test
    fun missingOrMalformedStoreFallsBackToDefaults() {
        assertEquals(EvEmojiDefaultDeck, decodeRecentEmojis(null))
        assertEquals(EvEmojiDefaultDeck, decodeRecentEmojis("🍕\n🍕"))
        assertEquals(EvEmojiDefaultDeck, decodeRecentEmojis("🍕\n🏠\n✈️\n🎉\n#use\n🏠"))
    }
}
