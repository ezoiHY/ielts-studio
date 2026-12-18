package local.ieltsstudio.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.floor

/**
 * Seconds since 1970, the same REAL value the Mac app writes to study.db.
 * Keeping one Double end to end preserves the exact comparisons the store relies on.
 */
typealias Epoch = Double

fun now(): Epoch = System.currentTimeMillis() / 1000.0

/** Local calendar arithmetic, matching `Calendar.current` in the Mac app. */
object Days {
    @Volatile var zone: ZoneId = ZoneId.systemDefault()

    fun date(t: Epoch): LocalDate {
        val whole = floor(t)
        return Instant.ofEpochSecond(whole.toLong(), ((t - whole) * 1e9).toLong()).atZone(zone).toLocalDate()
    }

    fun start(date: LocalDate): Epoch = date.atStartOfDay(zone).toEpochSecond().toDouble()

    fun startOfDay(t: Epoch): Epoch = start(date(t))

    /** Whole calendar days between the two local dates. */
    fun between(from: Epoch, to: Epoch): Int = ChronoUnit.DAYS.between(date(from), date(to)).toInt()

    fun adding(days: Int, to: Epoch): Epoch = start(date(to).plusDays(days.toLong()))

    /** Start and end of the local day containing [t]. */
    fun interval(t: Epoch): Pair<Epoch, Epoch> {
        val day = date(t)
        return start(day) to start(day.plusDays(1))
    }

    /** Local wall-clock time on the day [offset] days from [t]. */
    fun at(hour: Int, minute: Int = 0, offset: Int = 0, t: Epoch = now()): Epoch =
        date(t).plusDays(offset.toLong()).atTime(hour, minute).atZone(zone).toEpochSecond().toDouble()
}
