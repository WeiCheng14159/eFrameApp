package io.github.weicheng14159.einknfc.image

import kotlin.math.roundToInt

/** An 8-bit greyscale image: [px] holds 0 (black) .. 255 (white), row-major. */
class Gray(val width: Int, val height: Int, val px: IntArray) {
    init {
        require(width > 0 && height > 0) { "empty image ${width}x$height" }
        require(px.size == width * height) { "expected ${width * height} pixels, got ${px.size}" }
    }

    operator fun get(x: Int, y: Int): Int = px[y * width + x]
}

/**
 * The "ink drawing" pipeline for the zen scans, ported from the earlier Python/PIL frame software:
 * trim the blank scan border, scale to fit, then cut to black and white at a per-image level.
 * A hard cut reads better than dithering on ink line art. Pure Kotlin, so it is unit-testable.
 */
object Ink {
    /** Grey above this counts as paper when trimming the scan border. */
    const val TRIM_BACKGROUND = 200

    /** Greyscale of ARGB pixels, with transparent areas treated as white paper. */
    fun gray(argb: IntArray, width: Int, height: Int): Gray =
        Gray(width, height, IntArray(argb.size) { onWhite(argb[it]) })

    /** Crops to the bounding box of everything darker than [background]; unchanged if nothing is. */
    fun trim(g: Gray, background: Int = TRIM_BACKGROUND): Gray {
        var left = g.width
        var top = g.height
        var right = -1
        var bottom = -1
        for (y in 0 until g.height) {
            for (x in 0 until g.width) {
                if (g[x, y] <= background) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        if (right < 0) return g
        return crop(g, left, top, right - left + 1, bottom - top + 1)
    }

    fun crop(g: Gray, x0: Int, y0: Int, w: Int, h: Int): Gray =
        Gray(w, h, IntArray(w * h) { i -> g[x0 + i % w, y0 + i / w] })

    /**
     * Per-image cut level: midway between the 1st and 95th grey percentiles, clamped to 32..224.
     * Otsu gets pulled to a bad valley by big dark backgrounds or paper borders; this follows the
     * usable tonal range and ignores dust and highlights.
     */
    fun autoThreshold(g: Gray): Int {
        val histogram = IntArray(256)
        g.px.forEach { histogram[it]++ }
        val low = percentile(histogram, g.px.size, 0.01)
        val high = percentile(histogram, g.px.size, 0.95)
        return ((low + high + 1) / 2).coerceIn(32, 224)
    }

    private fun percentile(histogram: IntArray, total: Int, fraction: Double): Int {
        val target = maxOf(1, (total * fraction).toInt())
        var seen = 0
        for (value in histogram.indices) {
            seen += histogram[value]
            if (seen >= target) return value
        }
        return 255
    }

    /**
     * Resizes to [w]x[h]. Shrinking averages every source pixel that falls in the target pixel
     * (a box filter): the scans shrink ~3.5x and plain bilinear sampling aliases fine ink lines.
     * Enlarging uses bilinear interpolation.
     */
    fun resize(g: Gray, w: Int, h: Int): Gray {
        require(w > 0 && h > 0)
        if (w == g.width && h == g.height) return g
        return if (w <= g.width && h <= g.height) boxShrink(g, w, h) else bilinear(g, w, h)
    }

    private fun boxShrink(g: Gray, w: Int, h: Int): Gray {
        val out = IntArray(w * h)
        val sx = g.width.toDouble() / w
        val sy = g.height.toDouble() / h
        for (ty in 0 until h) {
            val y0 = (ty * sy).toInt()
            val y1 = maxOf(y0 + 1, ((ty + 1) * sy).toInt().coerceAtMost(g.height))
            for (tx in 0 until w) {
                val x0 = (tx * sx).toInt()
                val x1 = maxOf(x0 + 1, ((tx + 1) * sx).toInt().coerceAtMost(g.width))
                var sum = 0L
                for (y in y0 until y1) {
                    val row = y * g.width
                    for (x in x0 until x1) sum += g.px[row + x]
                }
                out[ty * w + tx] = (sum / ((y1 - y0) * (x1 - x0))).toInt()
            }
        }
        return Gray(w, h, out)
    }

    private fun bilinear(g: Gray, w: Int, h: Int): Gray {
        val out = IntArray(w * h)
        for (ty in 0 until h) {
            val fy = ((ty + 0.5) * g.height / h - 0.5).coerceIn(0.0, (g.height - 1).toDouble())
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, g.height - 1)
            val dy = fy - y0
            for (tx in 0 until w) {
                val fx = ((tx + 0.5) * g.width / w - 0.5).coerceIn(0.0, (g.width - 1).toDouble())
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, g.width - 1)
                val dx = fx - x0
                val top = g[x0, y0] * (1 - dx) + g[x1, y0] * dx
                val bottom = g[x0, y1] * (1 - dx) + g[x1, y1] * dx
                out[ty * w + tx] = (top * (1 - dy) + bottom * dy + 0.5).toInt()
            }
        }
        return Gray(w, h, out)
    }

    /** Scales [g] to fit inside the page (times [zoom]) and centres it on white; overflow is cropped. */
    fun fitCentered(g: Gray, pageWidth: Int, pageHeight: Int, zoom: Double = 1.0): Gray {
        val scale = minOf(pageWidth.toDouble() / g.width, pageHeight.toDouble() / g.height) * zoom
        // Rounded, not truncated: truncation leaves a 1-pixel white line on the limiting side.
        val scaled = resize(g, maxOf(1, (g.width * scale).roundToInt()), maxOf(1, (g.height * scale).roundToInt()))
        val out = IntArray(pageWidth * pageHeight) { 255 }
        val ox = (pageWidth - scaled.width) / 2
        val oy = (pageHeight - scaled.height) / 2
        for (y in 0 until scaled.height) {
            val py = y + oy
            if (py !in 0 until pageHeight) continue
            for (x in 0 until scaled.width) {
                val pxX = x + ox
                if (pxX in 0 until pageWidth) out[py * pageWidth + pxX] = scaled[x, y]
            }
        }
        return Gray(pageWidth, pageHeight, out)
    }

    /** Grey strictly above [level] becomes white, the rest black. Returns ARGB pixels. */
    fun threshold(g: Gray, level: Int): IntArray =
        IntArray(g.px.size) { if (g.px[it] > level) Monochrome.WHITE else Monochrome.BLACK }

    /**
     * The whole zen pipeline: trim, fit, cut. [level] null picks the automatic per-image level,
     * which (as in the Python original) is measured after trimming and before scaling.
     */
    fun render(source: Gray, pageWidth: Int, pageHeight: Int, level: Int?, trim: Boolean = true): IntArray {
        val trimmed = if (trim) trim(source) else source
        val cut = level ?: autoThreshold(trimmed)
        return threshold(fitCentered(trimmed, pageWidth, pageHeight), cut)
    }

    private fun onWhite(argb: Int): Int {
        val alpha = (argb ushr 24) and 0xFF
        return (luma(argb) * alpha + 255 * (255 - alpha) + 127) / 255
    }

    private fun luma(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}
