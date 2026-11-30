package io.github.weicheng14159.einknfc.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import io.github.weicheng14159.einknfc.render.Draw.draw
import io.github.weicheng14159.einknfc.render.Draw.line
import io.github.weicheng14159.einknfc.render.Draw.usedHeight
import io.github.weicheng14159.einknfc.source.CalendarEvent
import io.github.weicheng14159.einknfc.source.DayAgenda
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Draws a calendar page for a black/white e-paper panel.
 *
 * Landscape: 1 day = date panel + agenda, 3/5 days = columns, 7 days = 4x2 grid + mini month.
 * Portrait: one stacked agenda for any range.
 *
 * Sizes are designed for 800x480 (7.5") and scale with the panel.
 */
class CalendarRenderer(
    private val use24h: Boolean,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val locale: Locale = Locale.getDefault(),
) {
    private var s = 1f
    private val Number.u: Float get() = toFloat() * s

    private val timeFormat = DateTimeFormatter.ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
    private val white = Color.WHITE
    private val black = Color.BLACK

    fun render(days: List<DayAgenda>, width: Int, height: Int, now: LocalDateTime = LocalDateTime.now(zone)): Bitmap {
        require(days.isNotEmpty())
        s = minOf(width, height) / 480f
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { drawColor(white) }
        val w = width.toFloat()
        val h = height.toFloat()
        when {
            height > width -> stackedAgenda(canvas, days, w, h, now)
            days.size == 1 -> todayPage(canvas, days[0], w, h, now)
            days.size <= 5 -> columnsPage(canvas, days, w, h, now)
            else -> weekGridPage(canvas, days, w, h, now)
        }
        return bitmap
    }

    // ---------------------------------------------------------------- Today (landscape)

    private fun todayPage(c: Canvas, day: DayAgenda, w: Float, h: Float, now: LocalDateTime) {
        val panelW = 250.u
        c.drawRect(0f, 0f, panelW, h, Draw.fill(black))
        val center = Layout.Alignment.ALIGN_CENTER
        val weekday = day.date.dayOfWeek.getDisplayName(TextStyle.FULL, locale).uppercase(locale)
        c.draw(Draw.layout(weekday, Draw.text(30.u, Draw.MEDIUM, white), panelW, align = center), 0f, 64.u)
        c.draw(Draw.layout(day.date.dayOfMonth.toString(), Draw.text(150.u, Draw.BOLD, white), panelW, align = center), 0f, 104.u)
        val monthYear = "${day.date.month.getDisplayName(TextStyle.FULL, locale)} ${day.date.year}"
        c.draw(Draw.layout(monthYear, Draw.text(28.u, Draw.REGULAR, white), panelW, align = center), 0f, 290.u)
        c.draw(Draw.layout(updatedLabel(now), Draw.text(18.u, Draw.REGULAR, white), panelW, align = center), 0f, h - 44.u)

        val x = panelW + 28.u
        val right = w - 24.u
        var y = 26.u
        val count = day.events.size
        val heading = if (count == 0) "Today" else "Today · $count event${if (count == 1) "" else "s"}"
        y += c.line(heading, x, y, Draw.text(26.u, Draw.BOLD))
        y += 8.u
        c.drawRect(x, y, right, y + 3.u, Draw.fill(black))
        y += 16.u

        if (day.events.isEmpty()) {
            c.line("Nothing scheduled", x, y + 40.u, Draw.text(32.u, Draw.MEDIUM))
            return
        }
        val timeW = (if (use24h) 92 else 124).u
        val titleX = x + timeW + 14.u
        val titleW = right - titleX
        val bottom = h - 20.u
        day.events.forEachIndexed { index, e ->
            val title = Draw.layout(e.title, Draw.text(27.u, Draw.MEDIUM), titleW, maxLines = 2)
            val location = e.location.takeIf { it.isNotBlank() }
                ?.let { Draw.layout(it, Draw.text(20.u, Draw.REGULAR), titleW) }
            val rowH = maxOf(title.usedHeight + (location?.usedHeight?.plus(2.u) ?: 0f), 56.u)
            if (y + rowH > bottom - if (index < count - 1) 30.u else 0f) {
                moreLabel(c, count - index, x, bottom - 26.u, 22.u)
                return
            }
            if (e.allDay) {
                c.line("All day", x, y + 3.u, Draw.text(22.u, Draw.BOLD))
            } else {
                c.line(startLabel(e, day.date), x, y + 2.u, Draw.text(25.u, Draw.BOLD))
                c.line(endLabel(e, day.date), x, y + 34.u, Draw.text(20.u, Draw.REGULAR))
            }
            c.draw(title, titleX, y)
            location?.let { c.draw(it, titleX, y + title.usedHeight + 2.u) }
            y += rowH + 12.u
            if (index < count - 1) c.drawRect(x, y - 7.u, right, y - 5.u, Draw.fill(black))
            y += 4.u
        }
    }

    // ---------------------------------------------------------------- 3 / 5 day columns

    private fun columnsPage(c: Canvas, days: List<DayAgenda>, w: Float, h: Float, now: LocalDateTime) {
        val top = pageHeader(c, days, w, now)
        val n = days.size
        val pad = 10.u
        val colW = (w - pad * 2) / n
        val wide = n <= 3
        val headerFont = (if (wide) 22 else 20).u
        val timeFont = (if (wide) 20 else 18).u
        val titleFont = (if (wide) 23 else 19).u
        val bottom = h - 10.u

        days.forEachIndexed { i, day ->
            val x0 = pad + i * colW
            val inner = colW - 16.u
            val x = x0 + 8.u
            if (i > 0) c.drawRect(x0 - 1.u, top + 4.u, x0 + 1.u, bottom, Draw.fill(black))

            // Day header: today is shown inverted.
            val headerH = 40.u
            val label = dayLabel(day.date, now.toLocalDate(), long = wide)
            val isToday = day.date == now.toLocalDate()
            val headerPaint = Draw.text(headerFont, Draw.BOLD, if (isToday) white else black)
            if (isToday) c.drawRoundRect(RectF(x - 2.u, top + 4.u, x + inner + 2.u, top + 4.u + headerH), 6.u, 6.u, Draw.fill(black))
            c.line(label, x + 8.u, top + 4.u + (headerH - Draw.lineHeight(headerPaint)) / 2, headerPaint, inner - 16.u)
            if (!isToday) c.drawRect(x, top + 4.u + headerH - 2.u, x + inner, top + 4.u + headerH, Draw.fill(black))

            var y = top + headerH + 16.u
            if (day.events.isEmpty()) {
                c.line("No events", x + 4.u, y, Draw.text(titleFont - 2.u, Draw.REGULAR))
                return@forEachIndexed
            }
            for ((index, e) in day.events.withIndex()) {
                val remaining = day.events.size - index
                val reserve = if (remaining > 1) 30.u else 0f
                val used = if (e.allDay) {
                    allDayPill(c, e.title, x, y, inner, Draw.text(timeFont, Draw.MEDIUM, white), bottom - reserve)
                } else {
                    timedBlock(c, e, day.date, x, y, inner, timeFont, titleFont, showEnd = wide, showLocation = wide, bottom - reserve)
                }
                if (used < 0) {
                    moreLabel(c, remaining, x + 4.u, bottom - 26.u, 19.u)
                    break
                }
                y += used + 14.u
            }
        }
    }

    /**
     * Timed event with a black accent bar. Near the bottom of a column it drops the location,
     * then wraps the title to one line, before giving up.
     * Returns height used, or -1 if it does not fit above [limit].
     */
    private fun timedBlock(
        c: Canvas, e: CalendarEvent, date: LocalDate, x: Float, y: Float, width: Float,
        timeFont: Float, titleFont: Float, showEnd: Boolean, showLocation: Boolean, limit: Float,
    ): Float {
        val textX = x + 12.u
        val textW = width - 12.u
        val timeText = if (showEnd) "${startLabel(e, date)} – ${endLabel(e, date)}" else startLabel(e, date)
        val timePaint = Draw.text(timeFont, Draw.BOLD)
        val titlePaint = Draw.text(titleFont, Draw.REGULAR)
        val maxTitleLines = if (showEnd) 3 else 2
        val variants = listOf(
            maxTitleLines to (showLocation && e.location.isNotBlank()),
            maxTitleLines to false,
            1 to false,
        ).distinct()
        for ((lines, withLocation) in variants) {
            val title = Draw.layout(e.title, titlePaint, textW, maxLines = lines)
            val location = if (withLocation) Draw.layout(e.location, Draw.text(titleFont - 5.u, Draw.REGULAR), textW) else null
            val height = Draw.lineHeight(timePaint) + 2.u + title.usedHeight + (location?.usedHeight?.plus(2.u) ?: 0f)
            if (y + height <= limit) {
                c.drawRect(x, y + 2.u, x + 4.u, y + height, Draw.fill(black))
                val cy = y + c.line(timeText, textX, y, timePaint, textW) + 2.u
                val titleH = c.draw(title, textX, cy)
                location?.let { c.draw(it, textX, cy + titleH + 2.u) }
                return height
            }
        }
        return -1f
    }

    private fun allDayPill(c: Canvas, title: String, x: Float, y: Float, width: Float, paint: android.text.TextPaint, limit: Float): Float {
        val h = Draw.lineHeight(paint) + 10.u
        if (y + h > limit) return -1f
        c.drawRoundRect(RectF(x, y, x + width, y + h), 6.u, 6.u, Draw.fill(black))
        c.line(title, x + 10.u, y + 5.u, paint, width - 20.u)
        return h
    }

    // ---------------------------------------------------------------- Week grid

    private fun weekGridPage(c: Canvas, days: List<DayAgenda>, w: Float, h: Float, now: LocalDateTime) {
        val top = pageHeader(c, days, w, now) + 6.u
        val pad = 10.u
        val cols = 4
        val cellW = (w - pad * 2) / cols
        val cellH = (h - top - pad) / 2
        val line = Paint().apply { color = black; strokeWidth = 2.u; style = Paint.Style.STROKE }
        val today = now.toLocalDate()

        for (i in 0 until 8) {
            val x = pad + (i % cols) * cellW
            val y = top + (i / cols) * cellH
            c.drawRect(x, y, x + cellW, y + cellH, line)
            if (i >= days.size) {
                miniMonth(c, today, x, y, cellW, cellH)
                continue
            }
            val day = days[i]
            val isToday = day.date == today
            val headerH = 32.u
            if (isToday) c.drawRect(x, y, x + cellW, y + headerH, Draw.fill(black))
            else c.drawRect(x, y + headerH - 2.u, x + cellW, y + headerH, Draw.fill(black))
            val headerPaint = Draw.text(19.u, Draw.BOLD, if (isToday) white else black)
            c.line(dayLabel(day.date, today, long = false), x + 10.u, y + (headerH - Draw.lineHeight(headerPaint)) / 2, headerPaint)

            val timePaint = Draw.text(17.u, Draw.CONDENSED_BOLD)
            val titlePaint = Draw.text(17.u, Draw.CONDENSED)
            val rowH = Draw.lineHeight(titlePaint) + 4.u
            val innerX = x + 8.u
            val innerW = cellW - 16.u
            var cy = y + headerH + 6.u
            val bottom = y + cellH - 4.u
            if (day.events.isEmpty()) {
                c.line("—", innerX, cy, titlePaint)
                continue
            }
            for ((index, e) in day.events.withIndex()) {
                val remaining = day.events.size - index
                if (cy + rowH * (if (remaining > 1) 2 else 1) > bottom) {
                    c.line("+$remaining more", innerX, cy, Draw.text(16.u, Draw.BOLD))
                    break
                }
                if (e.allDay) {
                    c.drawRoundRect(RectF(innerX - 3.u, cy, innerX + innerW + 3.u, cy + rowH - 2.u), 4.u, 4.u, Draw.fill(black))
                    c.line(e.title, innerX + 3.u, cy + 1.u, Draw.text(17.u, Draw.CONDENSED_BOLD, white), innerW - 6.u)
                } else {
                    val t = startLabel(e, day.date).replace(" ", "")
                    val tw = timePaint.measureText(t) + 6.u
                    c.line(t, innerX, cy + 1.u, timePaint)
                    c.line(e.title, innerX + tw, cy + 1.u, titlePaint, innerW - tw)
                }
                cy += rowH
            }
        }
    }

    private fun miniMonth(c: Canvas, today: LocalDate, x: Float, y: Float, w: Float, h: Float) {
        val ym = YearMonth.from(today)
        val title = Draw.text(19.u, Draw.BOLD)
        c.line(today.month.getDisplayName(TextStyle.FULL, locale), x + 10.u, y + 6.u, title)
        val cellW = (w - 12.u) / 7
        val rows = 7 // weekday names + up to 6 weeks
        val cellH = (h - 38.u) / rows
        val small = Draw.text(14.u, Draw.MEDIUM).apply { textAlign = Paint.Align.CENTER }
        val numbers = Draw.text(15.u, Draw.REGULAR).apply { textAlign = Paint.Align.CENTER }
        val gridTop = y + 34.u
        val first = java.time.temporal.WeekFields.of(locale).firstDayOfWeek
        for (d in 0 until 7) {
            val name = first.plus(d.toLong()).getDisplayName(TextStyle.NARROW, locale)
            c.drawText(name, x + 6.u + cellW * (d + 0.5f), gridTop + cellH * 0.7f, small)
        }
        val lead = (ym.atDay(1).dayOfWeek.value - first.value + 7) % 7
        for (day in 1..ym.lengthOfMonth()) {
            val slot = lead + day - 1
            val cx = x + 6.u + cellW * (slot % 7 + 0.5f)
            val cy = gridTop + cellH * (slot / 7 + 1)
            if (day == today.dayOfMonth) {
                c.drawCircle(cx, cy + cellH * 0.45f, cellH * 0.5f, Draw.fill(black))
                c.drawText(day.toString(), cx, cy + cellH * 0.7f, Draw.text(15.u, Draw.BOLD, white).apply { textAlign = Paint.Align.CENTER })
            } else {
                c.drawText(day.toString(), cx, cy + cellH * 0.7f, numbers)
            }
        }
    }

    // ---------------------------------------------------------------- Portrait agenda

    private fun stackedAgenda(c: Canvas, days: List<DayAgenda>, w: Float, h: Float, now: LocalDateTime) {
        val pad = 20.u
        val today = now.toLocalDate()
        var y = 22.u
        y += c.line(today.dayOfWeek.getDisplayName(TextStyle.FULL, locale), pad, y, Draw.text(26.u, Draw.MEDIUM))
        val dateLine = "${today.dayOfMonth} ${today.month.getDisplayName(TextStyle.FULL, locale)}"
        c.line(updatedLabel(now), w - pad - Draw.text(17.u).measureText(updatedLabel(now)), y + 18.u, Draw.text(17.u))
        y += c.line(dateLine, pad, y, Draw.text(42.u, Draw.BOLD)) + 8.u
        c.drawRect(pad, y, w - pad, y + 3.u, Draw.fill(black))
        y += 14.u

        val compact = days.size > 3
        val timeW = (if (use24h) 74 else 100).u
        val titlePaint = Draw.text((if (compact) 21 else 23).u, Draw.REGULAR)
        val timePaint = Draw.text((if (compact) 19 else 21).u, Draw.BOLD)
        val bottom = h - 16.u
        val totalEvents = days.sumOf { it.events.size }
        var shown = 0
        var pageFull = false

        for (day in days) {
            val barH = 36.u
            // Need room for the day bar, one row and the "+N more" line.
            if (y + barH + 8.u + Draw.lineHeight(titlePaint) + 30.u > bottom) break
            val isToday = day.date == today
            val barPaint = Draw.text(21.u, Draw.BOLD, if (isToday) white else black)
            if (isToday) c.drawRoundRect(RectF(pad, y, w - pad, y + barH), 6.u, 6.u, Draw.fill(black))
            else c.drawRect(pad, y + barH - 2.u, w - pad, y + barH, Draw.fill(black))
            c.line(dayLabel(day.date, today, long = true), pad + 10.u, y + (barH - Draw.lineHeight(barPaint)) / 2, barPaint)
            y += barH + 8.u

            if (day.events.isEmpty()) {
                y += c.line("No events", pad + 10.u, y, Draw.text(19.u, Draw.REGULAR)) + 10.u
                continue
            }
            for (e in day.events) {
                val title = Draw.layout(e.title, titlePaint, w - pad * 2 - timeW - 10.u, maxLines = if (compact) 1 else 2)
                val rowH = maxOf(title.usedHeight, Draw.lineHeight(timePaint))
                if (y + rowH + 30.u > bottom) { pageFull = true; break }
                c.line(if (e.allDay) "All day" else startLabel(e, day.date), pad + 10.u, y, timePaint)
                c.draw(title, pad + 10.u + timeW, y)
                y += rowH + 8.u
                shown++
            }
            if (pageFull) break
            y += 6.u
        }
        if (shown < totalEvents) moreLabel(c, totalEvents - shown, pad + 10.u, bottom - 26.u, 20.u)
    }

    // ---------------------------------------------------------------- shared bits

    /** Month title on the left, "Updated" on the right. Returns the y below the header rule. */
    private fun pageHeader(c: Canvas, days: List<DayAgenda>, w: Float, now: LocalDateTime): Float {
        val pad = 18.u
        val first = days.first().date
        val last = days.last().date
        val fmt = DateTimeFormatter.ofPattern("d MMM", locale)
        val title = "${first.month.getDisplayName(TextStyle.FULL, locale)} ${first.year}"
        val range = "${first.format(fmt)} – ${last.format(fmt)}"
        val y = 14.u
        val titlePaint = Draw.text(30.u, Draw.BOLD)
        c.line(title, pad, y, titlePaint)
        val rangePaint = Draw.text(22.u, Draw.REGULAR)
        c.line(range, pad + titlePaint.measureText(title) + 18.u, y + 7.u, rangePaint)
        val updated = updatedLabel(now)
        val small = Draw.text(17.u)
        c.line(updated, w - pad - small.measureText(updated), y + 10.u, small)
        val ruleY = y + Draw.lineHeight(titlePaint) + 6.u
        c.drawRect(pad, ruleY, w - pad, ruleY + 3.u, Draw.fill(black))
        return ruleY + 3.u
    }

    private fun moreLabel(c: Canvas, n: Int, x: Float, y: Float, size: Float) {
        c.line("+$n more", x, y, Draw.text(size, Draw.BOLD))
    }

    private fun dayLabel(date: LocalDate, today: LocalDate, long: Boolean): String {
        val short = "${date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)} ${date.dayOfMonth}"
        return when {
            !long -> short
            date == today -> "Today · $short"
            date == today.plusDays(1) -> "Tomorrow · $short"
            else -> "${date.dayOfWeek.getDisplayName(TextStyle.FULL, locale)} ${date.dayOfMonth}"
        }
    }

    private fun updatedLabel(now: LocalDateTime) = "Updated ${now.format(timeFormat).lowercase(locale)}"

    private fun clock(millis: Long) =
        Instant.ofEpochMilli(millis).atZone(zone).format(timeFormat).lowercase(locale)

    private fun dayStart(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()

    /** Start time, or "…" when the event began on an earlier day. */
    private fun startLabel(e: CalendarEvent, date: LocalDate) =
        if (e.begin < dayStart(date)) "…" else clock(e.begin)

    private fun endLabel(e: CalendarEvent, date: LocalDate) =
        if (e.end > dayStart(date.plusDays(1))) "…" else clock(e.end)
}
