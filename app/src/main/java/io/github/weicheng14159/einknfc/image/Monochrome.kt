package io.github.weicheng14159.einknfc.image

/** Converts colour pixels to pure black/white for a 1-bit panel. Pure Kotlin, no Android. */
object Monochrome {
    const val BLACK = 0xFF000000.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()

    /** Hard threshold: best for text and line art (calendar, notes). */
    fun threshold(pixels: IntArray, level: Int = 160): IntArray =
        IntArray(pixels.size) { if (luma(pixels[it]) >= level) WHITE else BLACK }

    /** Floyd–Steinberg error diffusion: best for photos. */
    fun dither(pixels: IntArray, width: Int, height: Int): IntArray {
        require(pixels.size == width * height)
        val lum = FloatArray(pixels.size) { luma(pixels[it]).toFloat() }
        val out = IntArray(pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val old = lum[i]
                val new = if (old >= 128f) 255f else 0f
                out[i] = if (new > 0f) WHITE else BLACK
                val err = old - new
                if (x + 1 < width) lum[i + 1] += err * 7 / 16
                if (y + 1 < height) {
                    if (x > 0) lum[i + width - 1] += err * 3 / 16
                    lum[i + width] += err * 5 / 16
                    if (x + 1 < width) lum[i + width + 1] += err * 1 / 16
                }
            }
        }
        return out
    }

    fun invert(pixels: IntArray): IntArray =
        IntArray(pixels.size) { if (pixels[it] == WHITE) BLACK else WHITE }

    private fun luma(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}
