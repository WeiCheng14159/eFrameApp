package io.github.weicheng14159.einknfc.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InkTest {

    private fun gray(w: Int, h: Int, f: (Int, Int) -> Int) = Gray(w, h, IntArray(w * h) { f(it % w, it / w) })

    @Test
    fun `trim crops to the ink and ignores light paper`() {
        // Paper (230) with a dark 3x2 mark at (4,5).
        val g = gray(10, 10) { x, y -> if (x in 4..6 && y in 5..6) 20 else 230 }
        val t = Ink.trim(g)
        assertEquals(3, t.width)
        assertEquals(2, t.height)
        assertTrue(t.px.all { it == 20 })
    }

    @Test
    fun `trim leaves a blank page unchanged`() {
        val g = gray(5, 5) { _, _ -> 255 }
        assertSame(g, Ink.trim(g))
    }

    @Test
    fun `auto threshold is the midpoint of the 1st and 95th percentiles`() {
        // 10% black ink at 0, 90% paper at 200 -> p1 = 0, p95 = 200 -> 100.
        val g = gray(100, 1) { x, _ -> if (x < 10) 0 else 200 }
        assertEquals(100, Ink.autoThreshold(g))
    }

    @Test
    fun `auto threshold is clamped`() {
        assertEquals(224, Ink.autoThreshold(gray(10, 10) { _, _ -> 255 }))
        assertEquals(32, Ink.autoThreshold(gray(10, 10) { _, _ -> 0 }))
    }

    @Test
    fun `shrinking averages whole blocks`() {
        // 4x2 -> 2x1: blocks are (0,0,255,255)=127 and (100,100,100,100)=100.
        val g = Gray(4, 2, intArrayOf(0, 255, 100, 100, 0, 255, 100, 100))
        val r = Ink.resize(g, 2, 1)
        assertEquals(listOf(127, 100), r.px.toList())
    }

    @Test
    fun `enlarging interpolates and keeps flat areas flat`() {
        val r = Ink.resize(gray(2, 2) { _, _ -> 90 }, 6, 6)
        assertEquals(36, r.px.size)
        assertTrue(r.px.all { it == 90 })
    }

    @Test
    fun `fit centres on white`() {
        // A 2x1 black bar fitted into 4x4 -> 4x2 bar in rows 1..2.
        val page = Ink.fitCentered(gray(2, 1) { _, _ -> 0 }, 4, 4)
        val rows = (0 until 4).map { y -> (0 until 4).map { x -> page[x, y] } }
        assertEquals(listOf(255, 255, 255, 255), rows[0])
        assertEquals(listOf(0, 0, 0, 0), rows[1])
        assertEquals(listOf(0, 0, 0, 0), rows[2])
        assertEquals(listOf(255, 255, 255, 255), rows[3])
    }

    @Test
    fun `render trims, fits and cuts to pure black and white`() {
        // A scan: wide light border, a dark square drawing in the middle.
        val scan = gray(300, 300) { x, y -> if (x in 100..199 && y in 100..199) 30 else 235 }
        val out = Ink.render(scan, 48, 80, level = null)
        assertEquals(48 * 80, out.size)
        assertTrue(out.all { it == Monochrome.BLACK || it == Monochrome.WHITE })
        // After trimming, the square fills the page width: the centre row is all black.
        assertTrue((0 until 48).all { x -> out[40 * 48 + x] == Monochrome.BLACK })
        // ...and above/below the square is white.
        assertEquals(Monochrome.WHITE, out[0])
    }

    @Test
    fun `fixed level is respected`() {
        val g = gray(8, 8) { _, _ -> 150 }
        assertTrue(Ink.render(g, 8, 8, level = 140, trim = false).all { it == Monochrome.WHITE })
        assertTrue(Ink.render(g, 8, 8, level = 160, trim = false).all { it == Monochrome.BLACK })
    }

    @Test
    fun `transparent pixels count as white paper`() {
        val transparentBlack = 0x00000000
        val halfBlack = 0x80000000.toInt()
        assertEquals(listOf(255, 127), Ink.gray(intArrayOf(transparentBlack, halfBlack), 2, 1).px.toList())
    }

    @Test
    fun `fitting fills the limiting side exactly`() {
        // Height-limited sources: truncating height * scale leaves the bottom row white for some widths.
        for (w in 1..60) {
            val page = Ink.fitCentered(gray(w, 997) { _, _ -> 0 }, 480, 800)
            val blackRows = (0 until 800).count { y -> (0 until 480).any { x -> page[x, y] == 0 } }
            assertEquals("source width $w", 800, blackRows)
        }
    }
}
