package io.github.weicheng14159.einknfc.source

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

private const val DAY = 86_400_000L

class AgendaTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val today = LocalDate.of(2026, 11, 30)

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 11, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun utcMidnight(day: Int) =
        LocalDate.of(2026, 11, day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun timed(title: String, day: Int, from: Int, to: Int) =
        CalendarEvent(title, at(day, from), at(day, to), allDay = false)

    @Test
    fun `events land on their own day, sorted, all-day first`() {
        val events = listOf(
            timed("Lunch", 30, 12, 13),
            timed("Standup", 30, 9, 10),
            CalendarEvent("Holiday", utcMidnight(30), utcMidnight(30) + DAY, allDay = true),
            CalendarEvent("Dentist", at(30, 8) + DAY, at(30, 9) + DAY, allDay = false), // Dec 1
        )
        val days = Agenda.groupByDay(events, today, 3, zone, at(30, 0), hideFinished = false)

        assertEquals(listOf("Holiday", "Standup", "Lunch"), days[0].events.map { it.title })
        assertEquals(listOf("Dentist"), days[1].events.map { it.title })
        assertEquals(emptyList<String>(), days[2].events.map { it.title })
    }

    @Test
    fun `all-day event is not shifted into the previous day by the time zone`() {
        // Stored as UTC midnight Dec 1 -> Dec 2; in Los Angeles that instant is Nov 30 16:00.
        val event = CalendarEvent("Trip", utcMidnight(30) + DAY, utcMidnight(30) + 2 * DAY, allDay = true)
        val days = Agenda.groupByDay(listOf(event), today, 3, zone, 0, hideFinished = false)
        assertEquals(listOf(0, 1, 0), days.map { it.events.size })
    }

    @Test
    fun `multi-day all-day event appears on each day`() {
        val event = CalendarEvent("Conference", utcMidnight(30), utcMidnight(30) + 3 * DAY, allDay = true)
        val days = Agenda.groupByDay(listOf(event), today, 5, zone, 0, hideFinished = false)
        assertEquals(listOf(1, 1, 1, 0, 0), days.map { it.events.size })
    }

    @Test
    fun `overnight event shows on both days`() {
        val event = CalendarEvent("Flight", at(30, 23), at(30, 23) + 3 * 3_600_000, allDay = false)
        val days = Agenda.groupByDay(listOf(event), today, 2, zone, 0, hideFinished = false)
        assertEquals(listOf(1, 1), days.map { it.events.size })
    }

    @Test
    fun `finished events are hidden on request`() {
        val events = listOf(timed("Early", 30, 8, 9), timed("Later", 30, 15, 16))
        val days = Agenda.groupByDay(events, today, 1, zone, at(30, 10), hideFinished = true)
        assertEquals(listOf("Later"), days[0].events.map { it.title })
    }
}
