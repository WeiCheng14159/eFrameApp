package io.github.weicheng14159.einknfc.epd

import android.nfc.Tag
import android.nfc.tech.NfcA

/** Writes a frame to a Waveshare panel through Android's NfcA API. Blocking. */
object NfcFlasher {
    /** The 7.5" panel can take well over a second to answer while it powers up. */
    private const val TIMEOUT_MS = 3000

    /**
     * @param currentTag returns the most recently discovered tag; it is asked again on every
     *   retry so a panel that dropped out and came back is picked up without a second tap.
     */
    fun flash(
        currentTag: () -> Tag?,
        model: DisplayModel,
        frame: ByteArray,
        flasher: ReliableFlasher = ReliableFlasher(),
        onProgress: (percent: Int, attempt: Int) -> Unit,
    ) = flasher.flash({ open(currentTag()) }, model, frame, onProgress)

    private fun open(tag: Tag?): PanelLink {
        if (tag == null) throw java.io.IOException("No display in range")
        val nfcA = NfcA.get(tag) ?: throw FlashException("This tag is not an NFC-A e-paper display", retryable = false)
        try {
            nfcA.connect()
            nfcA.timeout = TIMEOUT_MS
        } catch (e: Exception) {
            runCatching { nfcA.close() }
            throw e
        }
        return object : PanelLink {
            override fun transceive(command: ByteArray): ByteArray = nfcA.transceive(command)
            override fun close() = runCatching { nfcA.close() }.let { }
        }
    }
}
