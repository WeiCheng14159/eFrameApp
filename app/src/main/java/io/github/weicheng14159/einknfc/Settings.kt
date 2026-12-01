package io.github.weicheng14159.einknfc

import android.content.Context
import io.github.weicheng14159.einknfc.epd.DisplayModel
import io.github.weicheng14159.einknfc.source.CalendarRange

/** What gets drawn on the panel. */
enum class Source(val label: String) {
    COLLECTION("Collection"),
    CALENDAR("Calendar"),
    PHOTO("Photo"),
    BING("Bing"),
    NASA("NASA"),
    NOTE("Note"),
}

/** Where pages go: the Raspberry Pi frame over the network, or a passive panel tapped over NFC. */
enum class Output(val label: String) {
    FRAME("Wi-Fi frame"),
    NFC("NFC tag"),
}

/** How collection pictures are turned into black and white. */
enum class InkStyle(val label: String) {
    /** Trim the scan border and cut at a per-picture level (MyGallery's zen look). */
    INK_AUTO("Ink · auto"),
    /** Same, at the fixed [Settings.inkLevel]. */
    INK_FIXED("Ink · fixed"),
    /** Fit or fill and dither: for ordinary photos. */
    PHOTO("Photo"),
}

/** How the panel hangs on the wall; [degrees] rotates the page (clockwise) onto the panel. */
enum class Orientation(val label: String, val degrees: Int) {
    LANDSCAPE("Landscape", 0),
    PORTRAIT("Portrait", 90),
    LANDSCAPE_FLIPPED("Landscape ↻", 180),
    PORTRAIT_FLIPPED("Portrait ↻", 270),
}

data class Settings(
    val output: Output = Output.FRAME,
    // NFC panel
    val model: DisplayModel = DisplayModel.EPD_7IN5,
    val orientation: Orientation = Orientation.LANDSCAPE,
    val invert: Boolean = false,
    // content
    val source: Source = Source.COLLECTION,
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
    /** Collections in the rotation. Empty = all. */
    val collections: Set<String> = emptySet(),
    val inkStyle: InkStyle = InkStyle.INK_AUTO,
    val inkLevel: Int = 180,
    // Wi-Fi frame
    val frameUrl: String = DEFAULT_FRAME_URL,
    val frameToken: String = "",
    /** The MyGallery frame hangs portrait and rotates its pages 90° counter-clockwise onto the panel. */
    val frameOrientation: Orientation = Orientation.PORTRAIT_FLIPPED,
    /** Panel size reported by the frame server; kept so pages can be drawn offline. */
    val frameWidth: Int = 800,
    val frameHeight: Int = 480,
    /** Seconds each picture stays on the frame ([RotationInterval.MIN_S]..[RotationInterval.MAX_S]). */
    val rotationSeconds: Int = RotationInterval.DEFAULT_S,
    val shuffle: Boolean = false,
    /** Keep calendar / picture-of-the-day pages on the frame fresh from a background job. */
    val autoRefresh: Boolean = true,
) {
    /** Page size (before rotation onto the panel) for the selected [output]. */
    val pageWidth: Int get() = geometry(output).pageWidth
    val pageHeight: Int get() = geometry(output).pageHeight

    fun geometry(target: Output): Geometry = when (target) {
        Output.NFC -> Geometry(model.width, model.height, orientation.degrees)
        Output.FRAME -> Geometry(frameWidth, frameHeight, frameOrientation.degrees)
    }

    /** Only the fields that change what a page looks like; used to decide when to redraw. */
    fun pageKey(): Settings = copy(nasaApiKey = "", frameUrl = "", frameToken = "", rotationSeconds = 0, shuffle = false, autoRefresh = false)

    companion object {
        const val DEFAULT_FRAME_URL = "https://rpi0-epd0.tail22f2eb.ts.net"
    }
}

/** A panel of [panelWidth]x[panelHeight] pixels showing pages rotated clockwise by [degrees]. */
data class Geometry(val panelWidth: Int, val panelHeight: Int, val degrees: Int) {
    val pageWidth: Int get() = if (degrees % 180 == 0) panelWidth else panelHeight
    val pageHeight: Int get() = if (degrees % 180 == 0) panelHeight else panelWidth
}

/**
 * Persists [Settings] in SharedPreferences; the frame token goes in a separate file excluded from backups.
 * [name] selects the prefs file: [SETTINGS_FILE] for the live settings, [SENT_FILE] for a snapshot of
 * what was last sent to the frame (the background refresh redraws exactly that).
 */
class SettingsStore(context: Context, private val name: String = SETTINGS_FILE) {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val secrets = context.getSharedPreferences(SECRETS_FILE, Context.MODE_PRIVATE)

    fun load(): Settings {
        val d = Settings()
        // Installs from before the Wi-Fi frame were NFC-only: keep them on NFC after upgrading.
        val defaultOutput = if (!prefs.contains("output") && prefs.contains("model")) Output.NFC else d.output
        return Settings(
            output = enumOr(prefs.getString("output", null), defaultOutput),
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
            collections = prefs.getStringSet("collections", emptySet())!!.toSet(),
            inkStyle = enumOr(prefs.getString("inkStyle", null), d.inkStyle),
            inkLevel = prefs.getInt("inkLevel", d.inkLevel).coerceIn(1, 254),
            frameUrl = prefs.getString("frameUrl", d.frameUrl)!!,
            frameToken = secrets.getString("frameToken", d.frameToken)!!,
            frameOrientation = enumOr(prefs.getString("frameOrientation", null), d.frameOrientation),
            frameWidth = prefs.getInt("frameWidth", d.frameWidth),
            frameHeight = prefs.getInt("frameHeight", d.frameHeight),
            rotationSeconds = RotationInterval.clamp(
                when {
                    prefs.contains("rotationSeconds") -> prefs.getInt("rotationSeconds", d.rotationSeconds)
                    // Versions before 3-second intervals stored whole minutes.
                    prefs.contains("rotationMinutes") -> prefs.getInt("rotationMinutes", 5) * 60
                    else -> d.rotationSeconds
                },
            ),
            shuffle = prefs.getBoolean("shuffle", d.shuffle),
            autoRefresh = prefs.getBoolean("autoRefresh", d.autoRefresh),
        )
    }

    /** True once something has been saved under this name. */
    fun exists(): Boolean = prefs.contains("output")

    fun clear() = prefs.edit().clear().apply()

    fun save(s: Settings) {
        prefs.edit()
            .putString("output", s.output.name)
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
            .putStringSet("collections", s.collections)
            .putString("inkStyle", s.inkStyle.name)
            .putInt("inkLevel", s.inkLevel)
            .putString("frameUrl", s.frameUrl)
            .putString("frameOrientation", s.frameOrientation.name)
            .putInt("frameWidth", s.frameWidth)
            .putInt("frameHeight", s.frameHeight)
            .putInt("rotationSeconds", s.rotationSeconds)
            .remove("rotationMinutes")
            .putBoolean("shuffle", s.shuffle)
            .putBoolean("autoRefresh", s.autoRefresh)
            .apply()
        // Only the live settings own the token; a snapshot must never overwrite a newer one.
        if (name == SETTINGS_FILE) secrets.edit().putString("frameToken", s.frameToken).apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: default

    companion object {
        const val SETTINGS_FILE = "settings"
        const val SENT_FILE = "sent_settings"
        const val SECRETS_FILE = "secrets"
    }
}
