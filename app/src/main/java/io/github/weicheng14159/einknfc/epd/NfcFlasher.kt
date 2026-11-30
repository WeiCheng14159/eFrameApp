package io.github.weicheng14159.einknfc.epd

import android.nfc.Tag
import android.nfc.tech.NfcA

/** Writes a frame to a Waveshare panel through Android's NfcA API. Blocking. */
object NfcFlasher {
    /** The 7.5" panel can take well over a second to answer while it powers up. */
    private const val TIMEOUT_MS = 3000

    fun flash(tag: Tag, model: DisplayModel, frame: ByteArray, onProgress: (Int) -> Unit) {
        val nfcA = NfcA.get(tag) ?: throw FlashException("This tag is not an NFC-A e-paper display")
        nfcA.use {
            it.connect()
            it.timeout = TIMEOUT_MS
            WaveshareProtocol(it::transceive).write(model, frame, onProgress)
        }
    }
}
