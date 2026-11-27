package app.splitevenly.data.repository

import app.splitevenly.data.db.projection.MemberWithUserRow
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A web guest is a placeholder whose `created_by` is its own id; anyone else's placeholder was typed in. */
class MemberJoinedByLinkTest {
    private fun row(
        placeholder: Boolean,
        createdBy: String?,
    ) = MemberWithUserRow("p1", "Purity", placeholder, isAdmin = false, joinedAt = 0L, createdBy = createdBy)

    @Test
    fun selfCreatedPlaceholderJoinedByLink() {
        assertTrue(row(placeholder = true, createdBy = "p1").toDomain().joinedByLink)
    }

    @Test
    fun nameTypedBySomeoneElseDidNot() {
        assertFalse(row(placeholder = true, createdBy = "me").toDomain().joinedByLink)
        assertFalse(row(placeholder = true, createdBy = null).toDomain().joinedByLink)
    }

    @Test
    fun realAccountIsNotFlaggedAsAGuest() {
        assertFalse(row(placeholder = false, createdBy = "p1").toDomain().joinedByLink)
    }
}
