package app.splitevenly.ui.navigation

import app.splitevenly.core.error.AppError
import app.splitevenly.core.error.AppResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SyncRefreshTest {
    @Test
    fun aRefreshThatWorkedSaysNothing() {
        assertNull(refreshFailureText(AppResult.Ok(Unit)))
    }

    @Test
    fun noConnectionPointsAtTheConnection() {
        assertEquals(
            "Couldn't refresh. Check your connection and try again.",
            refreshFailureText(AppResult.Err(AppError.Network(AppError.Network.Kind.Offline))),
        )
    }

    @Test
    fun anyOtherFailureSaysToTryAgainLater() {
        assertEquals("Couldn't refresh. Try again in a moment.", refreshFailureText(AppResult.Err(AppError.NotAuthorized)))
    }
}
