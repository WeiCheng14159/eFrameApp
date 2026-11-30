package io.github.weicheng14159.einknfc.epd

import java.io.Closeable
import java.io.IOException

/** An open connection to a panel. Closing it releases the NFC link. */
interface PanelLink : Transceiver, Closeable {
    companion object {
        /** A link with nothing to close, for tests and adapters. */
        fun of(transceiver: Transceiver): PanelLink = object : PanelLink {
            override fun transceive(command: ByteArray): ByteArray = transceiver.transceive(command)
            override fun close() = Unit
        }
    }
}

/**
 * Runs [WaveshareProtocol] and survives the link dropping part-way through.
 *
 * The panel is powered by the phone's NFC field, so a small wobble of the phone, or the
 * panel's own power draw, can break the link in the middle of the 400-packet transfer.
 * Re-sending a single packet is unsafe (if the panel kept the packet but its reply was lost,
 * the image would shift), so a failed write starts again from "init" on a fresh connection.
 * [open] is called for every attempt and should return the most recently discovered tag,
 * because Android hands over a new tag object when the panel re-enters the field.
 *
 * Failures after "refresh" are not retried: the panel is already drawing the image.
 */
class ReliableFlasher(
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val reconnectWindowMs: Long = RECONNECT_WINDOW_MS,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
    }

    /**
     * Blocking: call from a background thread.
     * @param onProgress percent of the current attempt, and the attempt number (1-based).
     */
    fun flash(
        open: () -> PanelLink,
        model: DisplayModel,
        frame: ByteArray,
        onProgress: (percent: Int, attempt: Int) -> Unit,
    ) {
        var lastError: IOException? = null
        for (attempt in 1..maxAttempts) {
            val link = connect(open)
            onProgress(0, attempt)
            try {
                link.use { WaveshareProtocol(guarded(it), sleep).write(model, frame) { p -> onProgress(p, attempt) } }
                return
            } catch (e: FlashException) {
                if (!e.retryable) throw e
                lastError = e
            } catch (e: IOException) {
                lastError = e
            }
            sleep(SETTLE_MS) // let the panel lose power and reset before starting over
        }
        throw lastError!!
    }

    /** Opens a link, waiting up to [reconnectWindowMs] for the panel to come back after a drop. */
    private fun connect(open: () -> PanelLink): PanelLink {
        val deadline = clock() + reconnectWindowMs
        while (true) {
            try {
                return open()
            } catch (e: FlashException) {
                if (!e.retryable || clock() >= deadline) throw e
            } catch (e: Exception) {
                val error = asIo(e)
                if (clock() >= deadline) throw error
            }
            sleep(RECONNECT_POLL_MS)
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 4
        const val RECONNECT_WINDOW_MS = 6_000L
        private const val RECONNECT_POLL_MS = 200L
        private const val SETTLE_MS = 300L

        /** Android reports a stale or vanished tag with several exception types; treat them all as a lost link. */
        private fun guarded(link: Transceiver) = Transceiver { command ->
            try {
                link.transceive(command)
            } catch (e: IOException) {
                throw e
            } catch (e: RuntimeException) {
                throw asIo(e)
            }
        }

        private fun asIo(e: Exception): IOException = when (e) {
            is IOException -> e
            is SecurityException, is IllegalStateException -> IOException("Lost contact with the display", e)
            else -> throw e
        }
    }
}
