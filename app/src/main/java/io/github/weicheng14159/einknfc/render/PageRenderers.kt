package io.github.weicheng14159.einknfc.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import io.github.weicheng14159.einknfc.image.Bitmaps
import io.github.weicheng14159.einknfc.render.Draw.draw
import io.github.weicheng14159.einknfc.render.Draw.line
import io.github.weicheng14159.einknfc.render.Draw.usedHeight

/** A photo scaled to the page, with an optional caption strip along the bottom. */
object PhotoRenderer {
    fun render(photo: Bitmap, width: Int, height: Int, crop: Boolean, caption: String?): Bitmap {
        val s = minOf(width, height) / 480f
        val captionH = if (caption.isNullOrBlank()) 0 else (38 * s).toInt()
        val page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(page).apply { drawColor(Color.WHITE) }
        c.drawBitmap(Bitmaps.fit(photo, width, height - captionH, crop), 0f, 0f, null)
        if (captionH > 0) {
            c.drawRect(0f, (height - captionH).toFloat(), width.toFloat(), height - captionH + 2 * s, Draw.fill())
            val paint = Draw.text(20 * s, Draw.MEDIUM)
            c.line(caption!!, 14 * s, height - captionH + (captionH - Draw.lineHeight(paint)) / 2 + s, paint, width - 28 * s)
        }
        return page
    }
}

/** A text note (e.g. shared from Google Keep), auto-sized to fill the page. */
object NoteRenderer {
    fun render(title: String, body: String, width: Int, height: Int): Bitmap {
        val s = minOf(width, height) / 480f
        val page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(page).apply { drawColor(Color.WHITE) }
        val pad = 28 * s
        val textW = width - 2 * pad
        var y = 24 * s

        if (title.isNotBlank()) {
            val titleLayout = Draw.layout(title.trim(), Draw.text(36 * s, Draw.BOLD), textW, maxLines = 2)
            y += c.draw(titleLayout, pad, y) + 10 * s
            c.drawRect(pad, y, width - pad, y + 3 * s, Draw.fill())
            y += 18 * s
        }

        val available = height - y - 20 * s
        val text = body.trim()
        if (text.isEmpty()) return page
        // Largest font (36 -> 16 px) at which the whole body fits.
        var size = 36f
        while (size > 16f) {
            val probe = Draw.layout(text, Draw.text(size * s), textW, maxLines = Int.MAX_VALUE)
            if (probe.usedHeight <= available) break
            size -= 1f
        }
        val paint = Draw.text(size * s)
        val maxLines = (available / Draw.lineHeight(paint)).toInt().coerceAtLeast(1)
        c.draw(Draw.layout(text, paint, textW, maxLines = maxLines), pad, y)
        return page
    }
}
