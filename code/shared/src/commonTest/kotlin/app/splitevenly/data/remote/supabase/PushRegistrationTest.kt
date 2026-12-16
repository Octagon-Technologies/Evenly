package app.splitevenly.data.remote.supabase

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PushRegistrationTest {
    @Test
    fun rejectedDeviceBindingRotatesInsteadOfReassigningAndRetriesOffline() = runTest {
        val devices = mutableMapOf("old" to "a")
        var token = "old"
        var calls = 0
        registerInstallation(
            active = { calls < 4 },
            token = { token },
            register = {
                calls++
                when {
                    it in devices -> Registration.Rotate
                    calls == 2 -> Registration.Retry
                    else -> {
                        devices[it] = "b"
                        Registration.Saved
                    }
                }
            },
            rotate = { token = "fresh" },
        )
        assertEquals(3, calls)
        assertEquals(mapOf("old" to "a", "fresh" to "b"), devices)
    }

    @Test
    fun accountChangeDuringProviderReadPreventsStaleRegistration() = runTest {
        var active = true
        registerInstallation(
            active = { active },
            token = { active = false; "stale" },
            register = { error("registered after logout") },
            rotate = { error("rotated the next account") },
        )
    }
}
