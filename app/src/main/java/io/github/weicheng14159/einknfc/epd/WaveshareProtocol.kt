package io.github.weicheng14159.einknfc.epd

import java.io.IOException

/** Sends one raw ISO 14443-3A frame and returns the tag's reply. */
fun interface Transceiver {
    @Throws(IOException::class)
    fun transceive(command: ByteArray): ByteArray
}

/**
 * The display answered in a way we did not expect.
 * @param retryable false when starting the write again cannot help (wrong kind of tag or model,
 *   or the panel may already be drawing the image).
 * @param afterRefresh the refresh command was (or may have been) delivered, so the picture is
 *   probably changing; writing again right away would only start a second refresh.
 */
class FlashException(
    message: String,
    retryable: Boolean = true,
    val afterRefresh: Boolean = false,
) : IOException(message) {
    val retryable: Boolean = retryable && !afterRefresh
}

/**
 * Waveshare passive-NFC e-paper write sequence (NfcA, 0xCD command family).
 *
 * Ported from magic-epaper-app's `waveshare_nfc_protocol.dart` (Apache-2.0), with step
 * delays taken from the Flipper Zero nfc_eink poller. Command meanings follow nfc_eink:
 *
 * ```
 * CD 0D            init
 * CD 00 <type>     select panel type
 * CD 01            normal mode
 * CD 02            config 1
 * CD 03            power on
 * CD 05            config 2
 * CD 06            load to main
 * CD 07 00         prepare data
 * CD 08 <n> <..>   image data (n bytes)
 * CD 18            data done
 * CD 09            refresh
 * CD 0A            busy poll  -> FF 00 when finished
 * CD 04            power off
 * ```
 * Every command except the busy poll answers `00 00` on success.
 */
class WaveshareProtocol(
    private val transceiver: Transceiver,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    /** Blocking: call from a background thread. Throws [IOException] on failure. */
    fun write(model: DisplayModel, frame: ByteArray, onProgress: (Int) -> Unit = {}) {
        require(frame.size == model.frameBytes) { "Frame is ${frame.size} bytes, expected ${model.frameBytes}" }

        command("init", 0x0D)
        try {
            command("select type", 0x00, model.typeCode)
        } catch (e: FlashException) {
            throw FlashException("The display didn't accept the panel type. Check the display model in Settings.", retryable = false)
        }
        sleep(100)
        command("normal mode", 0x01); sleep(20)
        command("config 1", 0x02); sleep(20)
        command("power on", 0x03); sleep(20)
        command("config 2", 0x05); sleep(100)
        command("load to main", 0x06); sleep(100)
        command("prepare data", 0x07, 0x00)

        for (chunk in 0 until model.chunkCount) {
            val packet = ByteArray(3 + model.chunkSize)
            packet[0] = 0xCD.toByte()
            packet[1] = 0x08
            packet[2] = model.chunkSize.toByte()
            System.arraycopy(frame, chunk * model.chunkSize, packet, 3, model.chunkSize)
            expectOk("image chunk $chunk", send(packet))
            onProgress(chunk * 90 / model.chunkCount)
            sleep(2)
        }

        if (model.sendsTrailer) {
            // Vendor quirk for the HD panel: length byte says 120 but only 110 bytes follow.
            send(byteArrayOf(0xCD.toByte(), 0x08, 120) + ByteArray(110) { 0xFF.toByte() })
        }

        command("data done", 0x18); sleep(200)
        try {
            command("refresh", 0x09)
        } catch (e: IOException) {
            // Lost or garbled reply: the panel may already be drawing (refresh draws the most
            // power, so this is a common drop point). Writing again would start a second refresh.
            throw FlashException(
                "The display may still be updating. If the picture didn't change, tap again.",
                afterRefresh = true,
            )
        }
        onProgress(92)
        // From here on the panel is drawing; any failure must not trigger a second full write.
        try {
            sleep(2000)
            waitUntilIdle()
        } catch (e: FlashException) {
            throw FlashException(e.message.orEmpty(), afterRefresh = true)
        }
        onProgress(100)
    }

    private fun waitUntilIdle() {
        repeat(MAX_BUSY_POLLS) {
            try {
                val reply = send(bytes(0xCD, 0x0A))
                if (reply.size >= 2 && reply[0] == 0xFF.toByte() && reply[1] == 0.toByte()) {
                    command("power off", 0x04)
                    return
                }
            } catch (e: FlashException) {
                throw e
            } catch (e: Exception) {
                // The panel runs on NFC field power and often drops the link once the refresh
                // is under way (Android may throw IOException, SecurityException or
                // IllegalStateException). The image still finishes rendering.
                return
            }
            sleep(25)
        }
        throw FlashException("Display stayed busy after refresh", afterRefresh = true)
    }

    private fun command(name: String, vararg body: Int) {
        expectOk(name, send(bytes(0xCD, *body)))
    }

    private fun send(command: ByteArray): ByteArray = transceiver.transceive(command)

    private fun expectOk(name: String, reply: ByteArray) {
        if (reply.size < 2 || reply[0] != 0.toByte() || reply[1] != 0.toByte()) {
            throw FlashException("Display rejected '$name' (reply ${reply.toHex()})")
        }
    }

    companion object {
        private const val MAX_BUSY_POLLS = 240

        private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

        fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it) }
    }
}
