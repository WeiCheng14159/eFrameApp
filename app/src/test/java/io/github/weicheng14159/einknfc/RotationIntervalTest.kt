package io.github.weicheng14159.einknfc

import io.github.weicheng14159.einknfc.RotationInterval.Unit.HOUR
import io.github.weicheng14159.einknfc.RotationInterval.Unit.MIN
import io.github.weicheng14159.einknfc.RotationInterval.Unit.SEC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RotationIntervalTest {

    @Test
    fun `parses a value in each unit`() {
        assertEquals(3, RotationInterval.parse("3", SEC).seconds)
        assertEquals(300, RotationInterval.parse("5", MIN).seconds)
        assertEquals(7_200, RotationInterval.parse(" 2 ", HOUR).seconds)
    }

    @Test
    fun `enforces 3 seconds to 24 hours`() {
        assertEquals("At least 3 seconds", RotationInterval.parse("2", SEC).error)
        assertEquals("At least 3 seconds", RotationInterval.parse("0", MIN).error)
        assertEquals("At most 24 hours", RotationInterval.parse("25", HOUR).error)
        assertEquals("At most 24 hours", RotationInterval.parse("1441", MIN).error)
        assertEquals(86_400, RotationInterval.parse("24", HOUR).seconds)
    }

    @Test
    fun `rejects text that is not a whole number`() {
        listOf("", "abc", "1.5", "-3", "99999999999").forEach {
            val result = RotationInterval.parse(it, SEC)
            assertNull(it, result.seconds)
            assertEquals(it, "Enter a whole number", result.error)
        }
    }

    @Test
    fun `splits seconds into the largest whole unit`() {
        assertEquals(3 to SEC, RotationInterval.split(3))
        assertEquals(90 to SEC, RotationInterval.split(90))
        assertEquals(5 to MIN, RotationInterval.split(300))
        assertEquals(90 to MIN, RotationInterval.split(5_400))
        assertEquals(24 to HOUR, RotationInterval.split(86_400))
    }

    @Test
    fun `labels read naturally`() {
        assertEquals("3 sec", RotationInterval.label(3))
        assertEquals("90 sec", RotationInterval.label(90))
        assertEquals("5 min", RotationInterval.label(300))
        assertEquals("1 hour", RotationInterval.label(3_600))
        assertEquals("6 hours", RotationInterval.label(21_600))
    }

    @Test
    fun `clamps stored values into range`() {
        assertEquals(3, RotationInterval.clamp(1))
        assertEquals(86_400, RotationInterval.clamp(100_000))
        assertEquals(60, RotationInterval.clamp(60))
    }
}
