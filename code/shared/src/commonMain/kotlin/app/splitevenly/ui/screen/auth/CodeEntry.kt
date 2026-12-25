package app.splitevenly.ui.screen.auth

import androidx.compose.ui.text.TextRange

/** The length of every emailed code (Supabase "Email OTP Length"). */
internal const val CODE_LENGTH = 6

/**
 * The six boxes and the one being edited. An erased box keeps its place as a [GAP], so fixing the third
 * digit never shifts the ones after it.
 */
internal data class CodeEntry(val slots: String = "", val cursor: Int = 0) {
    val digits: String get() = slots.filter { it != GAP }
    val isComplete: Boolean get() = digits.length == CODE_LENGTH

    /** A filled box is selected so typing replaces it; an empty one takes a plain caret. */
    val selection: TextRange
        get() = if (cursor < slots.length) TextRange(cursor, cursor + 1) else TextRange(slots.length)

    fun digitAt(index: Int): String = slots.getOrNull(index)?.takeIf { it != GAP }?.toString().orEmpty()

    /** Moves to [index], or to the first empty box when the tap lands past the digits typed so far. */
    fun moveTo(index: Int): CodeEntry = copy(cursor = index.coerceIn(0, minOf(slots.length, CODE_LENGTH - 1)))

    /** Applies what the keyboard, autofill or paste turned the field's text into. */
    fun edited(text: String): CodeEntry {
        val before = slots.take(selection.min)
        val after = slots.drop(selection.max)
        val replaced = text.length >= before.length + after.length && text.startsWith(before) && text.endsWith(after)
        if (!replaced) return if (text.length < slots.length) erase() else of(text)
        val inserted = text.substring(before.length, text.length - after.length)
        val typed = inserted.filter { it in '0'..'9' }
        return when {
            typed.length >= CODE_LENGTH -> of(codeIn(inserted) ?: typed)
            typed.isNotEmpty() -> typed.fold(this) { entry, digit -> entry.type(digit) }
            text.length < slots.length -> erase()
            else -> this
        }
    }

    private fun type(digit: Char): CodeEntry {
        val filled = slots.take(cursor) + digit + slots.drop(cursor + 1)
        val gap = filled.indexOf(GAP)
        return CodeEntry(filled, if (gap >= 0) gap else filled.length.coerceAtMost(CODE_LENGTH - 1))
    }

    /** Clears the current box, or the one before it when the current box is already empty. */
    private fun erase(): CodeEntry {
        val target = if (digitAt(cursor).isEmpty()) cursor - 1 else cursor
        if (target < 0) return this
        val cleared = slots.take(target) + GAP + slots.drop(target + 1)
        return CodeEntry(cleared.trimEnd(GAP), target).let { it.copy(cursor = minOf(target, it.slots.length)) }
    }

    companion object {
        const val GAP = ' '

        /** The digits in [text] from the first box on, with the last filled box current once all six are in. */
        fun of(text: String): CodeEntry {
            val digits = text.filter { it in '0'..'9' }.take(CODE_LENGTH)
            return CodeEntry(digits, digits.length.coerceAtMost(CODE_LENGTH - 1))
        }
    }
}

private val CodePattern = Regex("""(?<!\d)\d{3}[ -]?\d{3}(?!\d)""")

/**
 * The one six-digit code in copied [text], or null. Two different candidates are ambiguous, and submitting
 * the wrong one would cost an attempt.
 */
internal fun codeIn(text: String): String? =
    CodePattern.findAll(text).map { match -> match.value.filter { it in '0'..'9' } }.distinct().singleOrNull()
