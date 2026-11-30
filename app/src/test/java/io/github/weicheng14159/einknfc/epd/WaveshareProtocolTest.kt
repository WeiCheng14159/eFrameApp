package io.github.weicheng14159.einknfc.epd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class WaveshareProtocolTest {

    /** Records every frame and answers like a healthy panel. */
    private class FakePanel(private val busyPolls: Int = 3) : Transceiver {
        val sent = mutableListOf<ByteArray>()
        private var polls = 0
        override fun transceive(command: ByteArray): ByteArray {
            sent += command
            val isBusyPoll = command.size == 2 && command[1] == 0x0A.toByte()
            if (isBusyPoll) return if (++polls > busyPolls) byteArrayOf(-1, 0) else byteArrayOf(0, 0)
            return byteArrayOf(0, 0)
        }
    }

    private val model = DisplayModel.EPD_7IN5
    private val frame = ByteArray(model.frameBytes) { it.toByte() }

    @Test
    fun `7in5 sends 400 data packets of 123 bytes`() {
        val panel = FakePanel()
        WaveshareProtocol(panel, sleep = {}).write(model, frame)

        val data = panel.sent.filter { it.size > 3 && it[1] == 0x08.toByte() }
        assertEquals(400, data.size)
        data.forEach {
            assertEquals(123, it.size)
            assertEquals(0xCD.toByte(), it[0])
            assertEquals(120.toByte(), it[2])
        }
        // Payload of packet k is frame[k*120 until (k+1)*120].
        assertArrayEquals(frame.copyOfRange(120 * 7, 120 * 8), data[7].copyOfRange(3, 123))
    }

    @Test
    fun `command order matches the vendor sequence`() {
        val panel = FakePanel(busyPolls = 0)
        WaveshareProtocol(panel, sleep = {}).write(model, frame)

        val control = panel.sent.filter { it[1] != 0x08.toByte() }.map { it.toList().map { b -> b.toInt() and 0xFF } }
        assertEquals(
            listOf(
                listOf(0xCD, 0x0D), listOf(0xCD, 0x00, 14), listOf(0xCD, 0x01), listOf(0xCD, 0x02),
                listOf(0xCD, 0x03), listOf(0xCD, 0x05), listOf(0xCD, 0x06), listOf(0xCD, 0x07, 0x00),
                listOf(0xCD, 0x18), listOf(0xCD, 0x09), listOf(0xCD, 0x0A), listOf(0xCD, 0x04),
            ),
            control,
        )
    }

    @Test
    fun `progress reaches 100`() {
        val progress = mutableListOf<Int>()
        WaveshareProtocol(FakePanel(), sleep = {}).write(model, frame) { progress += it }
        assertEquals(100, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun `a rejected command fails the write`() {
        val panel = Transceiver { cmd -> if (cmd[1] == 0x03.toByte()) byteArrayOf(1, 0) else byteArrayOf(0, 0) }
        val error = assertThrows(FlashException::class.java) {
            WaveshareProtocol(panel, sleep = {}).write(model, frame)
        }
        assertTrue(error.message!!.contains("power on"))
    }

    @Test
    fun `link drop during busy poll counts as success`() {
        val panel = Transceiver { cmd ->
            if (cmd.size == 2 && cmd[1] == 0x0A.toByte()) throw IOException("tag lost") else byteArrayOf(0, 0)
        }
        WaveshareProtocol(panel, sleep = {}).write(model, frame) // no exception
    }

    @Test
    fun `link drop on the final power-off still counts as success`() {
        val panel = Transceiver { cmd ->
            when (cmd[1]) {
                0x0A.toByte() -> byteArrayOf(-1, 0)
                0x04.toByte() -> throw IllegalStateException("tag out of date")
                else -> byteArrayOf(0, 0)
            }
        }
        WaveshareProtocol(panel, sleep = {}).write(model, frame) // no exception
    }

    @Test
    fun `failures before refresh can be retried, failures after it cannot`() {
        val early = Transceiver { cmd -> if (cmd[1] == 0x03.toByte()) byteArrayOf(1, 0) else byteArrayOf(0, 0) }
        assertTrue(assertThrows(FlashException::class.java) { WaveshareProtocol(early, sleep = {}).write(model, frame) }.retryable)

        val late = Transceiver { cmd ->
            when (cmd[1]) {
                0x0A.toByte() -> byteArrayOf(-1, 0)
                0x04.toByte() -> byteArrayOf(1, 0) // power off rejected
                else -> byteArrayOf(0, 0)
            }
        }
        val error = assertThrows(FlashException::class.java) { WaveshareProtocol(late, sleep = {}).write(model, frame) }
        assertFalse(error.retryable)
    }

    @Test
    fun `HD panel sends its trailer packet`() {
        val hd = DisplayModel.EPD_7IN5_HD
        val panel = FakePanel(busyPolls = 0)
        WaveshareProtocol(panel, sleep = {}).write(hd, ByteArray(hd.frameBytes))
        assertEquals(484 + 1, panel.sent.count { it.size > 3 && it[1] == 0x08.toByte() })
    }
}
