package io.github.weicheng14159.einknfc.image

import io.github.weicheng14159.einknfc.image.Monochrome.BLACK
import io.github.weicheng14159.einknfc.image.Monochrome.WHITE
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

class MonochromeTest {

    @Test
    fun `threshold maps light to white and dark to black`() {
        val out = Monochrome.threshold(intArrayOf(0xFFEEEEEE.toInt(), 0xFF202020.toInt()))
        assertArrayEquals(intArrayOf(WHITE, BLACK), out)
    }

    @Test
    fun `dithering mid grey gives roughly half black pixels`() {
        val w = 64
        val out = Monochrome.dither(IntArray(w * w) { 0xFF808080.toInt() }, w, w)
        val blackShare = out.count { it == BLACK } / (w * w).toDouble()
        assertEquals(0.5, blackShare, 0.05)
        assert(out.all { it == BLACK || it == WHITE })
    }

    @Test
    fun `dithering keeps pure colours pure`() {
        val out = Monochrome.dither(intArrayOf(WHITE, WHITE, BLACK, BLACK), 2, 2)
        assertArrayEquals(intArrayOf(WHITE, WHITE, BLACK, BLACK), out)
    }

    @Test
    fun `invert swaps black and white`() {
        val out = Monochrome.invert(intArrayOf(WHITE, BLACK))
        assertEquals(0, abs(out[0] - BLACK) + abs(out[1] - WHITE))
    }
}
