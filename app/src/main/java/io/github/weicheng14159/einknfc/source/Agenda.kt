package io.github.weicheng14159.einknfc.source

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

data class CalendarEvent(
    val title: String,
    /** Epoch millis. For all-day events these are UTC midnights (Android convention). */
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String = "",
)

data class DayAgenda(val date: LocalDate, val events: List<CalendarEvent>)

/** How many days the calendar page shows. */
enum class CalendarRange(val label: String, val days: Int) {
    TODAY("Today", 1),
    THREE_DAYS("3 days", 3),
    FIVE_DAYS("5 days", 5),
    WEEK("Week", 7),
}

object Agenda {

    /**
     * Splits event instances into one [DayAgenda] per day, starting at [start].
     * Events spanning midnight appear on every day they touch. All-day events come first,
     * then timed events by start time. With [hideFinished], timed events that ended before
     * [nowMillis] are dropped.
     */
    fun groupByDay(
        events: List<CalendarEvent>,
        start: LocalDate,
        days: Int,
        zone: ZoneId,
        nowMillis: Long,
        hideFinished: Boolean,
    ): List<DayAgenda> = (0 until days).map { offset ->
        val date = start.plusDays(offset.toLong())
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val todays = events.filter { e ->
            if (e.allDay) {
                val first = utcDate(e.begin)
                val last = utcDate(e.end).minusDays(1).let { if (it < first) first else it }
                !date.isBefore(first) && !date.isAfter(last)
            } else {
                val overlaps = e.begin < dayEnd && (e.end > dayStart || e.begin >= dayStart)
                overlaps && !(hideFinished && e.end <= nowMillis && e.end > e.begin)
            }
        }
        DayAgenda(date, todays.sortedWith(compareBy({ !it.allDay }, { it.begin }, { it.title })))
    }

    private fun utcDate(millis: Long): LocalDate =
        Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
}
