package io.github.weicheng14159.einknfc.source

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import java.time.LocalDate
import java.time.ZoneId

data class CalendarInfo(
    val id: Long,
    val name: String,
    val account: String,
    val accountType: String,
    val color: Int,
) {
    /** Friendly provider name for the account type used by the common sync adapters. */
    val provider: String
        get() = when {
            accountType == "com.google" -> "Google"
            accountType.contains("outlook", ignoreCase = true) ||
                accountType.contains("exchange", ignoreCase = true) ||
                accountType.contains("microsoft", ignoreCase = true) -> "Outlook"
            accountType.contains("samsung", ignoreCase = true) || accountType == "com.osp.app.signin" -> "Samsung"
            accountType == "LOCAL" -> "On this phone"
            else -> accountType.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
}

/**
 * Reads events from Android's calendar provider. Every account synced to the phone —
 * Google Calendar, Outlook (with "Sync calendars" on), Exchange, Samsung — shows up
 * here, so no cloud API keys or sign-in are needed. Requires READ_CALENDAR.
 */
class CalendarRepository(private val context: Context) {

    fun calendars(): List<CalendarInfo> {
        val projection = arrayOf(
            Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME,
            Calendars.ACCOUNT_TYPE, Calendars.CALENDAR_COLOR,
        )
        val result = mutableListOf<CalendarInfo>()
        context.contentResolver.query(Calendars.CONTENT_URI, projection, "${Calendars.VISIBLE} = 1", null, null)
            ?.use { c ->
                while (c.moveToNext()) {
                    result += CalendarInfo(
                        id = c.getLong(0),
                        name = c.getString(1).orEmpty(),
                        account = c.getString(2).orEmpty(),
                        accountType = c.getString(3).orEmpty(),
                        color = c.getInt(4),
                    )
                }
            }
        return result.sortedWith(compareBy({ it.provider }, { it.account }, { it.name }))
    }

    /**
     * @param calendarIds calendars to include; empty means every visible calendar.
     */
    fun agenda(
        start: LocalDate,
        days: Int,
        calendarIds: Set<Long>,
        hideFinished: Boolean,
        zone: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis(),
    ): List<DayAgenda> {
        // Pad the query window by a day on each side so UTC-based all-day events are not missed.
        val from = start.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = start.plusDays(days + 1L).atStartOfDay(zone).toInstant().toEpochMilli()

        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val projection = arrayOf(
            Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY,
            Instances.EVENT_LOCATION, Instances.CALENDAR_ID, Instances.STATUS,
        )
        val visible = calendars().map { it.id }.toSet()
        val wanted = if (calendarIds.isEmpty()) visible else calendarIds intersect visible

        val events = mutableListOf<CalendarEvent>()
        context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getLong(5) !in wanted) continue
                if (c.getInt(6) == Instances.STATUS_CANCELED) continue
                events += CalendarEvent(
                    title = c.getString(0)?.takeIf { it.isNotBlank() } ?: "(No title)",
                    begin = c.getLong(1),
                    end = c.getLong(2),
                    allDay = c.getInt(3) == 1,
                    location = c.getString(4).orEmpty(),
                )
            }
        }
        return Agenda.groupByDay(events, start, days, zone, nowMillis, hideFinished)
    }
}
