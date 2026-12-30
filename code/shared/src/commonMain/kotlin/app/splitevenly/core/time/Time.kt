package app.splitevenly.core.time

import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Small time helpers over the stdlib [kotlin.time.Clock] (06 §5.8 uses the same clock for UUIDv7).
 * Repositories take an injectable [Clock] (default [Clock.System]) so timestamps are deterministic
 * under test. Centralising the `ExperimentalTime` opt-in here keeps it out of every call site.
 *
 * Note: kotlinx-datetime 0.7.x moved `Clock`/`Instant` to the `kotlin.time` stdlib package, so
 * `kotlinx.datetime.Clock` no longer resolves — see the project build-gotchas memory.
 */

/**
 * Epoch milliseconds — the unit every `*_at` column stores (02 §7: `timestamptz` → `Long`).
 *
 * Passed through [ServerClock.clamp] because this is the one function every `*_at` write in the app
 * goes through, and an unbounded `updated_at` is what lets a single badly-clocked device pin a field
 * on everybody else's phone permanently (client-side last-write-wins has no other referee). The clamp
 * is the identity function until a Supabase response has taught us the server's clock, and identity
 * again for any device whose clock is within a minute of it — which is every healthy device.
 */
@OptIn(ExperimentalTime::class)
fun Clock.nowEpochMillis(): Long = ServerClock.clamp(now().toEpochMilliseconds())

/** The current hour (0-23) on the phone's local clock. */
@OptIn(ExperimentalTime::class)
fun Clock.localHour(): Int = now().toLocalDateTime(TimeZone.currentSystemDefault()).hour

/**
 * Today's date on the phone's own clock and time zone, as ISO-8601 ("YYYY-MM-DD"). This is the date a bill
 * is filed under and what "Today" means in the UI. [todayUtc] put a bill added just after midnight in
 * Nairobi on the previous day.
 */
@OptIn(ExperimentalTime::class)
fun Clock.localToday(): String = now().toLocalDateTime(TimeZone.currentSystemDefault()).date.toString()

/** An epoch-millis timestamp as the local calendar date it falls on, ISO-8601. */
@OptIn(ExperimentalTime::class)
fun localIsoDate(epochMillis: Long): String =
    Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.currentSystemDefault()).date.toString()

/**
 * Local noon on [isoDate] as epoch millis, for a payment dated by day only. Noon keeps the stored instant
 * on the same calendar day for anyone within twelve hours of the person who picked it.
 */
@OptIn(ExperimentalTime::class)
fun localNoonEpochMillis(isoDate: String): Long? =
    runCatching {
        kotlinx.datetime.LocalDate
            .parse(isoDate)
            .atTime(12, 0)
            .toInstant(TimeZone.currentSystemDefault())
            .toEpochMilliseconds()
    }.getOrNull()

/** Today's calendar date in UTC as an ISO-8601 string ("YYYY-MM-DD") — the FX rate-date key (03 §6). */
@OptIn(ExperimentalTime::class)
fun Clock.todayUtc(): String = now().toLocalDateTime(TimeZone.UTC).date.toString()

private val SHORT_MONTHS =
    listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** An epoch-millis `*_at` timestamp as a short local date ("Jul 3") for compact UI labels. */
@OptIn(ExperimentalTime::class)
fun shortDate(epochMillis: Long): String {
    val d =
        Instant
            .fromEpochMilliseconds(epochMillis)
            .toLocalDateTime(TimeZone.currentSystemDefault())
            .date
    return "${SHORT_MONTHS[d.month.number - 1]} ${d.day}"
}

/** An epoch-millis timestamp as a local date and time ("Nov 19, 9:58 PM"), for a payment's record line. */
@OptIn(ExperimentalTime::class)
fun shortDateTime(epochMillis: Long): String {
    val t = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.currentSystemDefault())
    val hour12 = if (t.hour % 12 == 0) 12 else t.hour % 12
    val minute = t.minute.toString().padStart(2, '0')
    val ampm = if (t.hour < 12) "AM" else "PM"
    return "${SHORT_MONTHS[t.date.month.number - 1]} ${t.date.day}, $hour12:$minute $ampm"
}
