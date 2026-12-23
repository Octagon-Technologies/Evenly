package app.splitevenly.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
    fun successiveDraftPicksReplaceDifferentSlotsAndProtectAnExistingFavorite() {
        var draft = EmojiDraft()
        draft = draft.select("🚀")
        assertEquals(listOf("🚀", "🏠", "✈️", "🎉"), draft.deckFrom(deck).slots)
        draft = draft.select("🦋")
        assertEquals(listOf("🚀", "🦋", "✈️", "🎉"), draft.deckFrom(deck).slots)
        val beforeReuse = draft.deckFrom(deck)
        draft = draft.select("✈️")
        assertEquals(beforeReuse.slots, draft.deckFrom(deck).slots)
        draft = draft.select("🐬")
        assertEquals(listOf("🚀", "🦋", "✈️", "🐬"), draft.deckFrom(deck).slots)
        assertEquals(listOf("🚀", "🦋", "✈️", "🐬"), draft.deckFrom(deck).useOrder)
        assertEquals("🐬", draft.selection("🎉"))
    }

    @Test
    fun fourNewPicksReplaceSlotsInOrder() {
        val newEmojis = listOf("🚀", "🦋", "🐬", "🪩")
        var draft = EmojiDraft()
        newEmojis.forEachIndexed { index, emoji ->
            draft = draft.select(emoji)
            assertEquals(newEmojis.take(index + 1) + deck.slots.drop(index + 1), draft.deckFrom(deck).slots)
        }
    }

    @Test
    fun acceptsOneCompleteEmojiGrapheme() {
        listOf("🦄", "❤", "❤️", "👨‍👩‍👧‍👦", "👩🏾‍🚀", "🇰🇪", "1️⃣", "👍🏽", "🏳️‍🌈", "🏴\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F").forEach {
            assertTrue(isSingleEmoji(it), it)
        }
    }

    @Test
    fun rejectsTextMultipleEmojisAndIncompleteSequences() {
        listOf("", "hello", "a🚀", "🚀 ", "1", "#", "🚀🦋", "🇰", "🇰🇪🇺🇸", "👍🏽🏽", "🚀🏽", "🏽", "👩‍", "👩‍a", "\uD83D", "🏴\uDB40\uDC67", "👩" + "‍👩".repeat(12)).forEach {
            assertFalse(isSingleEmoji(it), it)
        }
    }

    @Test
    fun noneChangesSelectionButKeepsPriorDraftPicks() {
        val draft = EmojiDraft().select("🍕")
        val cleared = draft.select("")
        assertEquals("", cleared.selection("🎉"))
        assertEquals(draft.deckFrom(deck), cleared.deckFrom(deck))
    }

    @Test
    fun initialSelectionDoesNotRecordAUseAndLateSavedDeckKeepsExplicitPicks() {
        val draft = EmojiDraft()
        assertEquals("👨‍👩‍👧‍👦", draft.selection("👨‍👩‍👧‍👦"))
        assertEquals(deck, draft.deckFrom(deck))
        val picked = draft.select("🚀").select("🦋")
        val saved = deck.use("🍕").use("🏠")
        assertEquals(saved.use("🚀").use("🦋"), picked.deckFrom(saved))
        assertEquals("🦋", picked.selection(saved.useOrder.last()))
    }

    @Test
    fun compoundEmojiHistoryRoundTripsWithoutTruncatingGlyphs() {
        val draft = EmojiDraft().select("👨‍👩‍👧‍👦").select("👩🏾‍🚀").select("🇰🇪").select("❤️")
        val result = draft.deckFrom(deck)
        assertEquals(draft.picks, result.slots)
        assertEquals(result, decodeRecentEmojis(encodeRecentEmojis(result)))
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
