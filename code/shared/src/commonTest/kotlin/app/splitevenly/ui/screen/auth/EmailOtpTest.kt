package app.splitevenly.ui.screen.auth

import androidx.compose.ui.text.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmailOtpTest {
    private fun CodeEntry.press(digit: Char) =
        edited(slots.replaceRange(selection.min, selection.max, digit.toString()))

    private fun CodeEntry.backspace(): CodeEntry {
        val from = if (selection.collapsed) (selection.min - 1).coerceAtLeast(0) else selection.min
        return edited(slots.removeRange(from, selection.max))
    }

    private fun typed(digits: String) = digits.fold(CodeEntry()) { entry, digit -> entry.press(digit) }

    @Test
    fun theSixthDigitCompletesTheCodeAndStaysCurrent() {
        assertEquals(false, typed("12345").isComplete)
        val full = typed("123456")
        assertTrue(full.isComplete)
        assertEquals(5, full.cursor)
        assertEquals(TextRange(5, 6), full.selection)
    }

    @Test
    fun afterARejectionTheLastDigitCanBeErasedOrTypedOver() {
        val full = typed("123456")
        assertEquals("12345", full.backspace().digits)
        assertEquals("1234", full.backspace().backspace().digits)
        assertEquals("123459", full.press('9').digits)
        assertEquals("123459", full.backspace().press('9').digits)
    }

    @Test
    fun aDigitInTheMiddleIsFixedWithoutMovingTheOthers() {
        val third = typed("123456").moveTo(2)
        assertEquals("129456", third.press('9').digits)
        val erased = third.backspace()
        assertEquals(listOf("1", "2", "", "4", "5", "6"), (0..5).map(erased::digitAt))
        assertEquals("129456", erased.press('9').digits)
    }

    @Test
    fun severalErasedBoxesFillInOrder() {
        val holes = typed("123456").moveTo(2).backspace().backspace()
        assertEquals(listOf("1", "", "", "4", "5", "6"), (0..5).map(holes::digitAt))
        assertEquals("178456", holes.press('7').press('8').digits)
    }

    @Test
    fun aTapPastTheTypedDigitsLandsOnTheNextEmptyBox() {
        assertEquals(2, typed("12").moveTo(5).cursor)
        assertEquals(0, CodeEntry().moveTo(3).cursor)
    }

    @Test
    fun autofillOrPasteReplacesWhateverWasThere() {
        assertEquals("482913", CodeEntry().edited("482 913").digits)
        assertEquals("482913", typed("123456").edited("482913").digits)
        assertEquals("482913", typed("123456").moveTo(2).edited("12" + "482913" + "456").digits)
    }

    @Test
    fun lettersAreIgnored() {
        assertEquals("12", typed("12").press('x').digits)
    }

    @Test
    fun findsTheOneCodeInCopiedText() {
        assertEquals("482913", codeIn("482913"))
        assertEquals("482913", codeIn(" 482 913\n"))
        assertEquals("482913", codeIn("Your Evenly sign-in code is 482913"))
        assertNull(codeIn("12345"))
        assertNull(codeIn("0712345678"))
        assertNull(codeIn("482913 or 111222"))
    }
}
