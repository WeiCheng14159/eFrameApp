package io.github.weicheng14159.einknfc.epd

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameEncoderTest {

    private val model = DisplayModel.EPD_7IN5
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    @Test
    fun `all white encodes as 0xFF and all black as 0x00`() {
        val w = FrameEncoder.encode(model, IntArray(800 * 480) { white })
        val b = FrameEncoder.encode(model, IntArray(800 * 480) { black })
        assertEquals(48_000, w.size)
        assertEquals(setOf(0xFF.toByte()), w.toSet())
        assertEquals(setOf(0.toByte()), b.toSet())
    }

    @Test
    fun `first pixel is the most significant bit`() {
        val pixels = IntArray(800 * 480) { white }
        pixels[0] = black            // byte 0, bit 7
        pixels[800 + 15] = black     // row 1 -> byte 100 + 1, bit 0
        val frame = FrameEncoder.encode(model, pixels)
        assertEquals(0x7F, frame[0].toInt() and 0xFF)
        assertEquals(0xFE, frame[101].toInt() and 0xFF)
    }

    @Test
    fun `frame server format has black as 1`() {
        val pixels = IntArray(16 * 2) { white }
        pixels[0] = black            // byte 0, bit 7
        pixels[16 + 15] = black      // row 1 -> byte 3, bit 0
        val frame = FrameEncoder.encodeBlackIsOne(pixels, 16, 2)
        assertEquals(listOf(0x80, 0x00, 0x00, 0x01), frame.map { it.toInt() and 0xFF })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `width must be a whole number of bytes`() {
        FrameEncoder.encodeBlackIsOne(IntArray(12), 12, 1)
    }
}
