package app.splitevenly.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlin.test.Test
import kotlin.test.assertEquals

class SheetScrollHandoffTest {
    private var offsetY = 0f
    private var fingerDown = false
    private val handoff =
        SheetScrollHandoff(
            fingerDown = { fingerDown },
            offsetY = { offsetY },
            dragBy = { delta ->
                val before = offsetY
                offsetY = (offsetY + delta).coerceAtLeast(0f)
                offsetY - before
            },
            settle = {},
        )

    private fun leftoverPull(y: Float) = handoff.onPostScroll(Offset.Zero, Offset(0f, y), NestedScrollSource.UserInput)

    @Test
    fun aFieldScrolledIntoViewLeavesTheSheetInPlace() {
        // Opening the keyboard asks for this once per frame.
        repeat(20) { assertEquals(Offset(0f, 26f), leftoverPull(26f), "nothing behind the sheet may react either") }
        assertEquals(0f, offsetY)
    }

    @Test
    fun aFingerPullingPastTheTopMovesTheSheet() {
        fingerDown = true
        leftoverPull(40f)
        assertEquals(40f, offsetY)
    }

    @Test
    fun reversingThePullRaisesTheSheetBeforeTheListScrolls() {
        fingerDown = true
        leftoverPull(40f)
        val taken = handoff.onPreScroll(Offset(0f, -60f), NestedScrollSource.UserInput)
        assertEquals(Offset(0f, -40f), taken)
        assertEquals(0f, offsetY)
    }
}
