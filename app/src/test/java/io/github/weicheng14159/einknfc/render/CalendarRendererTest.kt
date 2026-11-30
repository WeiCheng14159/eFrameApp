package io.github.weicheng14159.einknfc.render

import android.graphics.Bitmap
import io.github.weicheng14159.einknfc.image.Bitmaps
import io.github.weicheng14159.einknfc.image.Monochrome
import io.github.weicheng14159.einknfc.source.Agenda
import io.github.weicheng14159.einknfc.source.CalendarEvent
import io.github.weicheng14159.einknfc.source.CalendarRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * Renders every calendar layout with realistic sample data, checks the output size, and saves
 * the 1-bit result to app/build/previews/ so the layouts can be eyeballed without a panel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CalendarRendererTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val today = LocalDate.of(2026, 11, 30)
    private val now = LocalDateTime.of(2026, 11, 30, 7, 45)

    private fun at(dayOffset: Int, h: Int, m: Int = 0) =
        today.plusDays(dayOffset.toLong()).atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private fun timed(title: String, d: Int, h: Int, m: Int, minutes: Int, location: String = "") =
        CalendarEvent(title, at(d, h, m), at(d, h, m) + minutes * 60_000L, false, location)

    private fun allDay(title: String, d: Int, days: Int = 1): CalendarEvent {
        val start = today.plusDays(d.toLong()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return CalendarEvent(title, start, start + days * 86_400_000L, true)
    }

    private val sample = listOf(
        allDay("Mom's birthday", 0),
        timed("Team standup", 0, 9, 0, 15, "Zoom"),
        timed("Design review: e-ink calendar layout", 0, 10, 30, 60, "Room 4B"),
        timed("Lunch with Alex", 0, 12, 30, 60, "Tartine"),
        timed("1:1 with manager", 0, 15, 0, 30),
        timed("Gym", 0, 18, 0, 60),
        timed("Dentist", 1, 8, 30, 45, "123 Main St"),
        timed("Sprint planning", 1, 13, 0, 90),
        allDay("Conference", 2, 2),
        timed("Keynote", 2, 9, 0, 60, "Hall A"),
        timed("Flight to Seattle", 3, 17, 40, 130, "SFO T2"),
        timed("Dinner", 4, 19, 0, 90),
        timed("Farmers market", 5, 9, 0, 120),
        timed("Hike", 6, 8, 0, 240),
        timed("Call grandma", 6, 17, 0, 30),
    )

    private fun renderAndSave(range: CalendarRange, width: Int, height: Int, name: String): Bitmap {
        val days = Agenda.groupByDay(sample, today, range.days, zone, 0, hideFinished = false)
        val page = CalendarRenderer(use24h = false, zone = zone, locale = Locale.US).render(days, width, height, now)
        val mono = Bitmaps.toMonochrome(page, dither = false, invert = false)
        System.getProperty("previews.dir")?.let { dir ->
            File(dir).mkdirs()
            File(dir, "$name.png").outputStream().use { mono.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return mono
    }

    private fun check(range: CalendarRange, w: Int, h: Int, name: String) {
        val bmp = renderAndSave(range, w, h, name)
        assertEquals(w, bmp.width)
        assertEquals(h, bmp.height)
        val black = Bitmaps.pixels(bmp).count { it == Monochrome.BLACK }
        assertTrue("page looks empty", black > w * h / 100)
    }

    @Test fun today() = check(CalendarRange.TODAY, 800, 480, "calendar_today")
    @Test fun threeDays() = check(CalendarRange.THREE_DAYS, 800, 480, "calendar_3day")
    @Test fun fiveDays() = check(CalendarRange.FIVE_DAYS, 800, 480, "calendar_5day")
    @Test fun week() = check(CalendarRange.WEEK, 800, 480, "calendar_week")
    @Test fun portraitThreeDays() = check(CalendarRange.THREE_DAYS, 480, 800, "calendar_3day_portrait")
    @Test fun portraitWeek() = check(CalendarRange.WEEK, 480, 800, "calendar_week_portrait")
}
