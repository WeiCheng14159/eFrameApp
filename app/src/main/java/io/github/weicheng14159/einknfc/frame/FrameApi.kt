package io.github.weicheng14159.einknfc.frame

import java.io.IOException

/** The frame server's rotation: which frames, how often, and in what order. */
data class Playlist(val frames: List<String>, val intervalS: Int, val shuffle: Boolean)

/** `GET /api/status`. [width]x[height] is the panel's native (unrotated) size. */
data class FrameStatus(
    val version: String,
    val panel: String,
    val backend: String,
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val playlist: Playlist,
    val current: String?,
    val shownAt: String?,
    val lastError: String?,
)

/**
 * A failed call to the frame server. [status] is the HTTP code, if there was a reply.
 * [transient] marks failures worth retrying later (network down, server 5xx); a bad address or a
 * rejected token won't fix itself.
 */
class FrameException(
    message: String,
    val status: Int? = null,
    cause: Throwable? = null,
    val transient: Boolean = status != null && status >= 500,
) : IOException(message, cause)

/**
 * The Raspberry Pi frame server (see docs/frame-api.md). Blocking calls: use a background thread.
 * Frames are panel-native, row-major, MSB first, bit 1 = black.
 */
interface FrameApi {
    fun status(): FrameStatus
    fun frames(): Set<String>
    fun putFrame(id: String, frame: ByteArray)
    fun setPlaylist(frames: List<String>, intervalS: Int, shuffle: Boolean, prune: Boolean): FrameStatus
    fun next(): FrameStatus

    companion object {
        val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,64}$")
        const val MIN_INTERVAL_S = 30
        const val MAX_INTERVAL_S = 86_400
    }
}
