package io.github.weicheng14159.einknfc.epd

/**
 * Packs a 1-bit image into a panel frame: row-major, 8 pixels per byte, most significant bit first.
 *
 * The two targets disagree on polarity:
 * - the NFC panels want bit = 1 for WHITE ([encode]);
 * - the Wi-Fi frame server (Waveshare SPI driver) wants bit = 1 for BLACK ([encodeBlackIsOne]).
 */
object FrameEncoder {

    /**
     * NFC frame. [pixels] are ARGB (already black/white), exactly `model.width * model.height` long.
     * A pixel counts as white when its luminance is above 50%.
     */
    fun encode(model: DisplayModel, pixels: IntArray): ByteArray =
        pack(pixels, model.width, model.height, whiteBit = 1)

    /** Wi-Fi frame server format: bit 1 = black. */
    fun encodeBlackIsOne(pixels: IntArray, width: Int, height: Int): ByteArray =
        pack(pixels, width, height, whiteBit = 0)

    private fun pack(pixels: IntArray, width: Int, height: Int, whiteBit: Int): ByteArray {
        require(width % 8 == 0) { "Panel width $width is not a multiple of 8" }
        require(pixels.size == width * height) { "Expected ${width}x$height pixels, got ${pixels.size}" }
        val out = ByteArray(width * height / 8)
        for (i in out.indices) {
            var value = 0
            val base = i * 8
            for (bit in 0 until 8) {
                val white = isWhite(pixels[base + bit])
                value = (value shl 1) or (if (white) whiteBit else 1 - whiteBit)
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
