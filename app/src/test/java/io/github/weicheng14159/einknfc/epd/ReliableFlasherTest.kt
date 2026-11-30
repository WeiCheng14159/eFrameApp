package io.github.weicheng14159.einknfc.epd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ReliableFlasherTest {

    private val model = DisplayModel.EPD_4IN2
    private val frame = ByteArray(model.frameBytes)

    /** A healthy panel connection that can be told to drop after [dropAfter] commands. */
    private class FakeLink(private val dropAfter: Int = Int.MAX_VALUE, private val busyReply: ByteArray? = null) : PanelLink {
        val sent = mutableListOf<ByteArray>()
        var closed = false
        override fun transceive(command: ByteArray): ByteArray {
            if (sent.size >= dropAfter) throw IOException("Tag was lost.")
            sent += command
            if (command.size == 2 && command[1] == 0x0A.toByte()) return busyReply ?: byteArrayOf(-1, 0)
            return byteArrayOf(0, 0)
        }
        override fun close() { closed = true }
        val dataPackets get() = sent.count { it.size > 3 && it[1] == 0x08.toByte() }
    }

    /** Clock that only moves when the flasher sleeps. */
    private class FakeTime {
        var now = 0L
        val sleep: (Long) -> Unit = { now += it }
        val clock: () -> Long = { now }
    }

    private fun flasher(time: FakeTime = FakeTime(), attempts: Int = 3) =
        ReliableFlasher(maxAttempts = attempts, reconnectWindowMs = 2_000, sleep = time.sleep, clock = time.clock)

    @Test
    fun `a clean write uses one connection`() {
        val link = FakeLink()
        var opens = 0
        val attempts = mutableListOf<Int>()
        flasher().flash({ opens++; link }, model, frame) { e -> if (e is FlashEvent.Progress) attempts += e.attempt }
        assertEquals(1, opens)
        assertEquals(model.chunkCount, link.dataPackets)
        assertTrue(link.closed)
        assertEquals(setOf(1), attempts.toSet())
    }

    @Test
    fun `a drop mid-transfer restarts from init on a fresh connection`() {
        val first = FakeLink(dropAfter = 40)
        val second = FakeLink()
        val links = ArrayDeque(listOf(first, second))
        val attempts = mutableListOf<Int>()

        flasher().flash({ links.removeFirst() }, model, frame) { e -> if (e is FlashEvent.Progress) attempts += e.attempt }

        assertTrue(first.closed)
        assertEquals(0x0D.toByte(), second.sent.first()[1]) // starts again with "init"
        assertEquals(model.chunkCount, second.dataPackets)
        assertEquals(listOf(1, 2), attempts.distinct())
    }

    @Test
    fun `waits for the display to come back after a drop`() {
        val time = FakeTime()
        var opens = 0
        val good = FakeLink()
        val open = {
            opens++
            when {
                opens == 1 -> FakeLink(dropAfter = 10)
                time.now < 1_000 -> throw IOException("Tag out of date") // phone lifted for a moment
                else -> good
            }
        }
        flasher(time).flash(open, model, frame) {}
        assertEquals(model.chunkCount, good.dataPackets)
        assertTrue(opens > 2)
    }

    @Test
    fun `gives up after the last attempt with the last error`() {
        var opens = 0
        val open = {
            opens++
            val n = opens
            PanelLink.of { throw IOException("drop $n") }
        }
        val error = assertThrows(IOException::class.java) { flasher(attempts = 3).flash(open, model, frame) {} }
        assertEquals(3, opens)
        assertEquals("drop 3", error.message)
    }

    @Test
    fun `a first tap that cannot connect fails straight away`() {
        val time = FakeTime()
        var opens = 0
        assertThrows(IOException::class.java) {
            flasher(time).flash({ opens++; throw IOException("Tag out of date") }, model, frame) {}
        }
        assertEquals(1, opens)
        assertEquals(0L, time.now)
    }

    @Test
    fun `stops waiting when the display does not come back`() {
        val time = FakeTime()
        var opens = 0
        val lost = IOException("Tag out of date")
        val open = { if (opens++ == 0) FakeLink(dropAfter = 10) else throw lost }
        val error = assertThrows(IOException::class.java) {
            flasher(time).flash(open, model, frame) {}
        }
        assertSame(lost, error)
        assertTrue("gave up after the window", time.now in 2_000L..4_000L)
    }

    @Test
    fun `a display that stays busy after refresh is not written again`() {
        var opens = 0
        val open = { opens++; FakeLink(busyReply = byteArrayOf(0, 0)) }
        assertThrows(FlashException::class.java) {
            flasher().flash(open, model, frame) {}
        }
        assertEquals(1, opens)
    }

    @Test
    fun `a retry is reported with where the write broke`() {
        val links = ArrayDeque(listOf(FakeLink(dropAfter = 60), FakeLink()))
        val events = mutableListOf<FlashEvent>()
        flasher().flash({ links.removeFirst() }, model, frame) { events += it }
        val retry = events.filterIsInstance<FlashEvent.Retrying>().single()
        assertEquals(1, retry.failedAttempt)
        assertTrue("broke during the image data", retry.percent in 1..89)
        assertEquals(FlashEvent.Progress(100, 2), events.last())
    }

    @Test
    fun `a drop on the refresh command is not written again`() {
        var opens = 0
        val open = {
            opens++
            PanelLink.of { cmd -> if (cmd[1] == 0x09.toByte()) throw IOException("Tag was lost.") else byteArrayOf(0, 0) }
        }
        val error = assertThrows(FlashException::class.java) { flasher().flash(open, model, frame) {} }
        assertEquals(false, error.retryable)
        assertEquals(1, opens)
    }

    @Test
    fun `a rejected refresh is not written again`() {
        var opens = 0
        val open = {
            opens++
            PanelLink.of { cmd -> if (cmd[1] == 0x09.toByte()) byteArrayOf(1, 0) else byteArrayOf(0, 0) }
        }
        val error = assertThrows(FlashException::class.java) { flasher().flash(open, model, frame) {} }
        assertTrue(error.afterRefresh)
        assertEquals(1, opens)
    }

    @Test
    fun `a wrong panel type is reported once, not retried`() {
        var opens = 0
        val open = {
            opens++
            PanelLink.of { cmd -> if (cmd[1] == 0x00.toByte()) byteArrayOf(1, 0) else byteArrayOf(0, 0) }
        }
        val error = assertThrows(FlashException::class.java) { flasher().flash(open, model, frame) {} }
        assertTrue(error.message!!.contains("display model"))
        assertEquals(1, opens)
    }

    @Test
    fun `the reconnect window outlasts Android's presence check`() {
        assertTrue(ReliableFlasher.RECONNECT_WINDOW_MS > ReliableFlasher.PRESENCE_CHECK_DELAY_MS)
        assertTrue("longer than the pause after refresh", ReliableFlasher.PRESENCE_CHECK_DELAY_MS > 2_000)
    }

    // ------------------------------------------------------------------ FreshTagOpener

    private class Tag(val name: String)

    @Test
    fun `opener gives a tag one reconnect, then leaves it alone`() {
        val tagA = Tag("a")
        val touched = mutableListOf<String>()
        val opener = FreshTagOpener({ tagA }) { t -> touched += t.name; FakeLink() }
        opener()
        opener()
        repeat(5) { assertThrows(IOException::class.java) { opener() } }
        assertEquals(listOf("a", "a"), touched)
    }

    @Test
    fun `opener stops touching a tag that failed to connect`() {
        val tagA = Tag("a")
        var touches = 0
        val opener = FreshTagOpener({ tagA }) { touches++; throw SecurityException("Tag is out of date") }
        assertThrows(SecurityException::class.java) { opener() }
        repeat(5) { assertThrows(IOException::class.java) { opener() } }
        assertEquals(1, touches)
    }

    @Test
    fun `opener switches to the tag Android hands over next`() {
        var current: Tag? = Tag("a")
        val touched = mutableListOf<String>()
        val opener = FreshTagOpener({ current }) { t -> touched += t.name; if (t.name == "a") throw IOException("lost") else FakeLink() }
        assertThrows(IOException::class.java) { opener() }
        assertThrows(IOException::class.java) { opener() } // still the stale tag
        current = Tag("b")
        opener()
        assertEquals(listOf("a", "b"), touched)
    }

    @Test
    fun `a drop is recovered through a newly discovered tag`() {
        val time = FakeTime()
        val stale = Tag("old")
        val fresh = Tag("new")
        val good = FakeLink()
        val opener = FreshTagOpener({ if (time.now < 3_000) stale else fresh }) { t ->
            if (t === stale) FakeLink(dropAfter = 30) else good
        }
        flasher(time).flash(opener, model, frame) {}
        assertEquals(model.chunkCount, good.dataPackets)
    }

    @Test
    fun `a tag that is not a display is not retried`() {
        var opens = 0
        val open: () -> PanelLink = { opens++; throw FlashException("not an NFC-A display", retryable = false) }
        assertThrows(FlashException::class.java) { flasher().flash(open, model, frame) {} }
        assertEquals(1, opens)
    }

    @Test
    fun `a rejected command is retried`() {
        var opens = 0
        val open = {
            opens++
            if (opens == 1) PanelLink.of { cmd -> if (cmd[1] == 0x03.toByte()) byteArrayOf(1, 0) else byteArrayOf(0, 0) }
            else FakeLink()
        }
        flasher().flash(open, model, frame) {}
        assertEquals(2, opens)
    }

    @Test
    fun `runtime errors from a stale tag count as a lost link`() {
        val stale = PanelLink.of { throw SecurityException("Permission Denial: Tag is out of date") }
        var opens = 0
        flasher().flash({ if (opens++ == 0) stale else FakeLink() }, model, frame) {}
        assertEquals(2, opens)
    }
}
