package io.github.weicheng14159.einknfc

import android.content.Context
import io.github.weicheng14159.einknfc.epd.DisplayModel
import io.github.weicheng14159.einknfc.source.CalendarRange

/** What gets drawn on the panel. */
enum class Source(val label: String) {
    CALENDAR("Calendar"),
    PHOTO("Photo"),
    BING("Bing"),
    NASA("NASA"),
    NOTE("Note"),
}

/** How the panel hangs on the wall; [degrees] rotates the page onto the panel. */
enum class Orientation(val label: String, val degrees: Int) {
    LANDSCAPE("Landscape", 0),
    PORTRAIT("Portrait", 90),
    LANDSCAPE_FLIPPED("Landscape ↻", 180),
    PORTRAIT_FLIPPED("Portrait ↻", 270),
}

data class Settings(
    val model: DisplayModel = DisplayModel.EPD_7IN5,
    val orientation: Orientation = Orientation.LANDSCAPE,
    val invert: Boolean = false,
    val source: Source = Source.CALENDAR,
    val range: CalendarRange = CalendarRange.THREE_DAYS,
    /** Empty = all calendars on the phone. */
    val calendarIds: Set<Long> = emptySet(),
    val hideFinished: Boolean = true,
    val refreshOnTap: Boolean = true,
    val cropPhotos: Boolean = true,
    val showCaption: Boolean = true,
    val nasaApiKey: String = "",
    val noteTitle: String = "",
    val noteBody: String = "",
) {
    /** Page size before rotation onto the panel. */
    val pageWidth: Int get() = if (orientation.degrees % 180 == 0) model.width else model.height
    val pageHeight: Int get() = if (orientation.degrees % 180 == 0) model.height else model.width
}

/** Persists [Settings] in SharedPreferences. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): Settings {
        val d = Settings()
        return Settings(
            model = enumOr(prefs.getString("model", null), d.model),
            orientation = enumOr(prefs.getString("orientation", null), d.orientation),
            invert = prefs.getBoolean("invert", d.invert),
            source = enumOr(prefs.getString("source", null), d.source),
            range = enumOr(prefs.getString("range", null), d.range),
            calendarIds = prefs.getStringSet("calendarIds", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet(),
            hideFinished = prefs.getBoolean("hideFinished", d.hideFinished),
            refreshOnTap = prefs.getBoolean("refreshOnTap", d.refreshOnTap),
            cropPhotos = prefs.getBoolean("cropPhotos", d.cropPhotos),
            showCaption = prefs.getBoolean("showCaption", d.showCaption),
            nasaApiKey = prefs.getString("nasaApiKey", d.nasaApiKey)!!,
            noteTitle = prefs.getString("noteTitle", d.noteTitle)!!,
            noteBody = prefs.getString("noteBody", d.noteBody)!!,
        )
    }

    fun save(s: Settings) {
        prefs.edit()
            .putString("model", s.model.name)
            .putString("orientation", s.orientation.name)
            .putBoolean("invert", s.invert)
            .putString("source", s.source.name)
            .putString("range", s.range.name)
            .putStringSet("calendarIds", s.calendarIds.map { it.toString() }.toSet())
            .putBoolean("hideFinished", s.hideFinished)
            .putBoolean("refreshOnTap", s.refreshOnTap)
            .putBoolean("cropPhotos", s.cropPhotos)
            .putBoolean("showCaption", s.showCaption)
            .putString("nasaApiKey", s.nasaApiKey)
            .putString("noteTitle", s.noteTitle)
            .putString("noteBody", s.noteBody)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: default
}
