package app.splitevenly.ui.screen.bill

import app.splitevenly.core.id.UserId
import app.splitevenly.domain.expense.AssignOrder
import app.splitevenly.domain.expense.BillExtras
import app.splitevenly.domain.expense.BillItem
import app.splitevenly.domain.expense.ItemStatus
import app.splitevenly.domain.expense.SharedPortion
import app.splitevenly.domain.expense.splitBill
import app.splitevenly.ui.navigation.toggledMembers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExpenseEditorTest {
    @Test
    fun lastPriceTypedDrivesQuantityChanges() {
        val juice = editBillItemUi(null, "Passion Juice", 3, 165_000)
        assertEquals("550.00", juice.eachText)
        assertEquals("1650.00", juice.totalText)
        val each = juice.withEach("550.01").withQuantity(4)
        assertEquals(PriceDriver.EACH, each.driver)
        assertEquals(220_004L, priceToSubunits(each.totalText))
        val total = each.withTotal("10.00").withQuantity(3)
        assertEquals(PriceDriver.TOTAL, total.driver)
        assertEquals("3.33", total.eachText)
        assertEquals("10.00", total.totalText)
        assertEquals("2.50", total.withQuantity(4).eachText)
        assertEquals("10.00", total.withQuantity(4).withQuantity(3).totalText)
        assertEquals("9.99", total.withEach("3.33").totalText)
        assertEquals("", total.withTotal("").eachText)
        assertEquals("", each.withEach("").totalText)
    }

    @Test
    fun receiptNumbersKeepEveryDigitAndTheOriginalScale() {
        val catering = editBillItemUi(null, "Conference catering, buffet lunch", 3, 35_780_000)
        assertEquals("119266.67", catering.eachText)
        assertEquals("357,800.00", receiptPrice(priceToSubunits(catering.totalText), "KES"))
        assertEquals("119,266.67", receiptEach(35_780_000, 3, "KES"))
        assertEquals("1,890.00", receiptPrice(189_000, "USD"))
        assertEquals("3,600", receiptPrice(priceToSubunits(catering.withEach("1200").totalText), "JPY"))
        assertEquals("1,200", receiptEach(360_000, 3, "JPY"))
        assertEquals("333", receiptEach(100_000, 3, "JPY"))
        assertEquals("0", receiptPrice(0, "JPY"))
        assertEquals("1,200.50", receiptPrice(120_050, "JPY"))
        assertEquals(101L, priceToSubunits("1.005"))
        assertEquals(5L, priceToSubunits(".05"))
        assertEquals("357800.00", priceInput("357,800.00", whole = false))
        assertEquals("5.50", priceInput("5,50", whole = false))
        assertEquals(550L, priceToSubunits("5,50"))
        assertEquals("3600", priceInput("3,600", whole = true))
        assertEquals(null, priceInput("3.50", whole = true))
        assertEquals(0L, priceToSubunits("1..20"))
        val large = 9_007_199_254_740_993L
        assertEquals(large, priceToSubunits(editBillItemUi(null, "Large", 3, large).totalText))
        assertEquals(catering, catering.withEach("92233720368547758.07"))
    }

    @Test
    fun sharingASingleServingIsExactAndIndependentOfTapOrder() {
        val joy = UserId("joy")
        val me = UserId("me")
        for ((first, second) in listOf(joy to me, me to joy)) {
            val pizza = ClaimItemUi(
                "pizza", "Pizza", 1, 189_001,
                listOf(AssignRowUi("pizza__slot0", listOf(first.value), listOf("First"), 1, 189_001)),
                ItemStatus.RESOLVED,
            )
            val selected = pizza.toggledMembers(second.value)
            val result = splitBill(
                items = listOf(BillItem(pizza.id, pizza.lineTotalSubunits, 1)),
                individualClaims = emptyList(),
                sharedMembers = emptyList(),
                extras = BillExtras(),
                sharedPortions = listOf(SharedPortion(pizza.id, "pizza__slot0", 1, selected.map { UserId(it) })),
            )
            assertTrue(result.fullyResolved)
            assertEquals(mapOf(joy to 94_501L, me to 94_500L), result.perItemByUser.getValue("pizza"))
            assertEquals(pizza.lineTotalSubunits, result.owedByUser.values.sum())
            assertTrue(pizza.toggledMembers(first.value).isEmpty())
        }
        val ids = listOf("pizza", "juice")
        val session = AssignOrder.start(ids, emptySet(), "pizza")
        val next = AssignOrder.open(session, "juice", ids, setOf("pizza"))
        assertEquals("juice", next.activeItemId)
        assertEquals(listOf("pizza"), next.completed)
    }

    @Test
    fun reopeningAnIncompleteSheetPreservesTheFirstEmptySlot() {
        val rows = listOf(
            AssignRowUi("juice__slot2", listOf("me"), listOf("You"), 1, 55_000),
            AssignRowUi("juice__slot0", listOf("joy"), listOf("Joy"), 1, 55_000),
        )
        val line = ClaimItemUi("juice", "Juice", 3, 165_000, rows, ItemStatus.UNCLAIMED)
        assertEquals(listOf(setOf("joy"), emptySet(), setOf("me")), line.editableServings())
        assertEquals(1, line.editableServings().firstEmptyServing())
        val pizza = line.copy(
            quantity = 1, status = ItemStatus.RESOLVED,
            rows = listOf(AssignRowUi("pizza__slot0", listOf("joy", "me"), listOf("Joy", "You"), 1, 189_001)),
        )
        assertEquals("Split: Joy and You", pizza.assigneeLine())
    }

    @Test
    fun localMatchesPreferExactNamesAndRecognizeTheViewer() {
        val me = PickerPersonUi("me", "Ana", true)
        val nina = PickerPersonUi("n", "Nina", false)
        val people = listOf(me, nina, PickerPersonUi("nk", "Nina K", false))
        assertEquals(listOf(nina), personMatches(people, "  NINA "))
        assertEquals(listOf(me), personMatches(people, "you"))
        assertEquals(listOf(me), personMatches(people, "ana"))
        assertEquals(2, personMatches(people, "ni").size)
        val entry = NameEntry()
        listOf("Joy", "Amara", "Liam").forEach {
            entry.type(it)
            entry.picked(it.lowercase(), it)
            assertEquals("", entry.text)
        }
        assertEquals(listOf("Liam", "Amara", "Joy"), entry.added.map { it.name })
        entry.type("LiamS")
        assertEquals("S", entry.text)
    }
}
