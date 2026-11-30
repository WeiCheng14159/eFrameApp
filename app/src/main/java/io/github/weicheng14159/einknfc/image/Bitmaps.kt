package io.github.weicheng14159.einknfc.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import java.nio.ByteBuffer

/** Android-side image helpers: decode, fit, rotate, convert to 1-bit. */
object Bitmaps {

    /** Longest edge we keep after decoding; plenty for an 880-pixel panel. */
    private const val MAX_DECODE_EDGE = 2000

    fun decode(context: Context, uri: Uri): Bitmap =
        decode(ImageDecoder.createSource(context.contentResolver, uri))

    fun decode(bytes: ByteArray): Bitmap = decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))

    private fun decode(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > MAX_DECODE_EDGE) {
                val scale = MAX_DECODE_EDGE.toFloat() / longest
                decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            }
        }

    /**
     * Scales [src] onto a white [width]x[height] canvas.
     * @param crop true = fill the canvas and crop the overflow, false = letterbox the whole image.
     */
    fun fit(src: Bitmap, width: Int, height: Int, crop: Boolean): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out).apply { drawColor(Color.WHITE) }
        val scale = if (crop) maxOf(width / src.width.toFloat(), height / src.height.toFloat())
        else minOf(width / src.width.toFloat(), height / src.height.toFloat())
        val w = src.width * scale
        val h = src.height * scale
        val dst = RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        canvas.drawBitmap(src, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun rotate(src: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return src
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    fun pixels(src: Bitmap): IntArray =
        IntArray(src.width * src.height).also { src.getPixels(it, 0, src.width, 0, 0, src.width, src.height) }

    fun fromPixels(pixels: IntArray, width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }

    /** @param dither Floyd–Steinberg for photos; false = sharp threshold for text pages. */
    fun toMonochrome(src: Bitmap, dither: Boolean, invert: Boolean): Bitmap {
        val px = pixels(src)
        var mono = if (dither) Monochrome.dither(px, src.width, src.height) else Monochrome.threshold(px)
        if (invert) mono = Monochrome.invert(mono)
        return fromPixels(mono, src.width, src.height)
    }
}
