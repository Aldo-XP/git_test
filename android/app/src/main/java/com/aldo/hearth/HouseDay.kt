package com.aldo.hearth

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime

/**
 * The house day turns over at 4 AM, not midnight. Same rule as the server
 * (DAY_START_HOUR in server.js): a chore finished at 1 AM still counts for the
 * evening before, and the widget keeps yesterday's list until morning.
 */
object HouseDay {
    const val START_HOUR = 4

    fun today(now: LocalDateTime = LocalDateTime.now()): LocalDate =
        if (now.hour < START_HOUR) now.toLocalDate().minusDays(1) else now.toLocalDate()

    /** When the current house day began, in epoch millis. */
    fun startedAt(now: ZonedDateTime = ZonedDateTime.now()): Long =
        today(now.toLocalDateTime()).atTime(START_HOUR, 0).atZone(now.zone).toInstant().toEpochMilli()

    /** How long until just after the next turnover. */
    fun untilNextTurnover(now: ZonedDateTime = ZonedDateTime.now()): Duration {
        val next = today(now.toLocalDateTime()).plusDays(1).atTime(START_HOUR, 0, 30).atZone(now.zone)
        val wait = Duration.between(now, next)
        return if (wait.isNegative) Duration.ofMinutes(1) else wait
    }
}
