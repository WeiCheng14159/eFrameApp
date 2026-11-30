package io.github.weicheng14159.einknfc.render

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.text.format.DateFormat
import androidx.core.content.ContextCompat
import io.github.weicheng14159.einknfc.Geometry
import io.github.weicheng14159.einknfc.InkStyle
import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.epd.FrameEncoder
import io.github.weicheng14159.einknfc.image.Bitmaps
import io.github.weicheng14159.einknfc.image.Ink
import io.github.weicheng14159.einknfc.image.Monochrome
import io.github.weicheng14159.einknfc.source.CalendarRepository
import io.github.weicheng14159.einknfc.source.ImageCache
import java.io.File
import java.time.LocalDate

/** Draws the 1-bit page for a source. Shared by the screen, NFC writes and the background refresh. */
class PageBuilder(
    private val context: Context,
    private val calendarRepo: CalendarRepository,
    private val images: ImageCache,
) {
    fun hasCalendarPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /**
     * The page (in page orientation, before rotation onto the panel) for [s]'s source, sized for
     * [target]; null when there is nothing to show yet. [collectionImage] is the picture to draw
     * when the source is [Source.COLLECTION].
     */
    fun build(s: Settings, target: Output, collectionImage: File? = null): Bitmap? {
        val g = s.geometry(target)
        val w = g.pageWidth
        val h = g.pageHeight
        val (page, isPhoto) = when (s.source) {
            Source.COLLECTION -> return collectionImage?.let { collectionPage(it, s, g) }
            Source.CALENDAR -> {
                if (!hasCalendarPermission()) return null
                val days = calendarRepo.agenda(LocalDate.now(), s.range.days, s.calendarIds, s.hideFinished)
                CalendarRenderer(DateFormat.is24HourFormat(context)).render(days, w, h) to false
            }
            Source.NOTE -> {
                if (s.noteTitle.isBlank() && s.noteBody.isBlank()) return null
                NoteRenderer.render(s.noteTitle, s.noteBody, w, h) to false
            }
            Source.PHOTO, Source.BING, Source.NASA -> {
                val entry = images[s.source] ?: return null
                PhotoRenderer.render(entry.bitmap, w, h, s.cropPhotos, entry.caption.takeIf { s.showCaption }) to true
            }
        }
        return Bitmaps.toMonochrome(page, dither = isPhoto, invert = s.invert)
    }

    /** A collection picture: the zen "ink" treatment, or a dithered photo. */
    fun collectionPage(file: File, s: Settings, g: Geometry): Bitmap {
        val w = g.pageWidth
        val h = g.pageHeight
        val photo = Bitmaps.decode(file.readBytes())
        if (s.inkStyle == InkStyle.PHOTO) {
            return Bitmaps.toMonochrome(PhotoRenderer.render(photo, w, h, s.cropPhotos, null), dither = true, invert = s.invert)
        }
        val gray = Ink.gray(Bitmaps.pixels(photo), photo.width, photo.height)
        val level = if (s.inkStyle == InkStyle.INK_FIXED) s.inkLevel else null
        val mono = Ink.render(gray, w, h, level)
        return Bitmaps.fromPixels(if (s.invert) Monochrome.invert(mono) else mono, w, h)
    }

    /** Describes everything that shapes a collection frame, so cached frames are reused only when valid. */
    fun collectionKey(file: File, s: Settings, g: Geometry): String =
        listOf(
            RENDER_VERSION, file.absolutePath, file.length(), file.lastModified(), g,
            s.inkStyle, if (s.inkStyle == InkStyle.INK_FIXED) s.inkLevel else 0, s.invert,
            if (s.inkStyle == InkStyle.PHOTO) s.cropPhotos else true,
        ).joinToString("|")

    companion object {
        /** Bump when the drawing code changes so cached frames are redrawn. */
        private const val RENDER_VERSION = "ink-v1"

        /** Rotates [page] onto the panel and packs it for the Wi-Fi frame (bit 1 = black). */
        fun frameBytes(page: Bitmap, g: Geometry): ByteArray {
            val panel = Bitmaps.rotate(page, g.degrees)
            require(panel.width == g.panelWidth && panel.height == g.panelHeight) {
                "Page ${panel.width}x${panel.height} doesn't match the ${g.panelWidth}x${g.panelHeight} panel"
            }
            return FrameEncoder.encodeBlackIsOne(Bitmaps.pixels(panel), panel.width, panel.height)
        }
    }
}
