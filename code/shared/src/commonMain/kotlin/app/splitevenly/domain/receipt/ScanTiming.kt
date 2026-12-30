package app.splitevenly.domain.receipt

import app.splitevenly.platform.isDebugBuild
import kotlin.time.TimeSource

/** Debug-build step timings for one receipt read, printed as `SCAN +<ms> <step>`. */
object ScanTiming {
    private var start = TimeSource.Monotonic.markNow()

    fun begin() {
        start = TimeSource.Monotonic.markNow()
        step("begin")
    }

    fun step(name: String) {
        if (isDebugBuild()) println("SCAN +${start.elapsedNow().inWholeMilliseconds} $name")
    }
}
