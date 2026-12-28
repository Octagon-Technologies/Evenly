package app.splitevenly.platform

import kotlin.test.Test
import kotlin.test.assertEquals

class AnalyticsUnlinkTest {
    @Test
    fun dropsDatabaseIdsAndKeepsTheRest() {
        val sent =
            unlinkable(
                mapOf("group_id" to "g", "scan_id" to "s", "expense_id" to "e", "user_id" to "u", "item_id" to "i", "item_count" to 3),
            )
        assertEquals(mapOf<String, Any>("item_count" to 3), sent)
    }
}
