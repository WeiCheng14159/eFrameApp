package io.github.weicheng14159.einknfc.epd

/**
 * Packs a 1-bit image into the Waveshare frame layout:
 * row-major, 8 pixels per byte, most significant bit first, bit = 1 means WHITE.
 */
object FrameEncoder {

    /**
     * @param pixels ARGB pixels (already black/white), exactly `model.width * model.height` long.
     * A pixel counts as white when its luminance is above 50%.
     */
    fun encode(model: DisplayModel, pixels: IntArray): ByteArray {
        require(pixels.size == model.width * model.height) {
            "Expected ${model.width}x${model.height} pixels, got ${pixels.size}"
        }
        val out = ByteArray(model.frameBytes)
        for (i in out.indices) {
            var value = 0
            val base = i * 8
            for (bit in 0 until 8) {
                value = value shl 1
                if (isWhite(pixels[base + bit])) value = value or 1
            }
            out[i] = value.toByte()
        }
        return out
    }

    private fun isWhite(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000 > 128
    }
}
