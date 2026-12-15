package app.splitevenly.ui.screen.bill

import app.splitevenly.ui.navigation.attachPendingPages
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BillDraftIntegrityTest {
    @Test
    fun receiptOnlySaveRetainsFailedPageForRetryWithoutRepeatingTheFirst() = runTest {
        val pages = listOf("first", "second")
        val attached = mutableSetOf<String>()
        val queued = mutableListOf<String>()
        assertFalse(attachPendingPages(pages, attached) {
            if (it == "first") queued.add(it) else false
        })
        assertFalse(attachPendingPages(pages, attached) { error("queue unavailable") })
        assertEquals(setOf("first"), attached)
        assertTrue(attachPendingPages(pages, attached) { queued.add(it) })
        assertEquals(pages, queued)
        assertEquals(pages.toSet(), attached)
    }

    @Test
    fun noSavePathCanDropAnUnnamedPricedLine() {
        val draft = ItemizedBillState()
        draft.items = listOf(editBillItemUi(null, "Bread", 1, 1000), editBillItemUi(null, "  ", 2, 4000))
        assertEquals(5000L, draft.totalSubunits)
        for (action in BillNext.entries) {
            assertFailsWith<IllegalArgumentException> {
                draft.submit("Dinner", setOf("guest"), "payer", "2026-12-13", action)
            }
        }
        draft.items = listOf(draft.items.first(), draft.items.last().copy(label = "Pizza"), editBillItemUi(null, "", 1, 0L))
        for (action in BillNext.entries) {
            val saved = draft.submit("Dinner", setOf("guest"), "payer", "2026-12-13", action)
            assertEquals(listOf("Bread", "Pizza"), saved.items.map { it.label })
            assertEquals(draft.totalSubunits, saved.items.sumOf { priceToSubunits(it.totalText) })
        }
    }
}
