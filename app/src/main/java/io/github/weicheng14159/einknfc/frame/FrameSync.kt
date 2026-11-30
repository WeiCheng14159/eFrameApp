package io.github.weicheng14159.einknfc.frame

import java.io.IOException
import java.security.MessageDigest

/**
 * One frame of a playlist. [render] is only called when the server doesn't have [id] yet; it returns
 * null for a picture that can't be drawn (e.g. a damaged file), which is then left out.
 */
class FramePage(val id: String, val render: () -> ByteArray?)

/** The frame's state after a push, and the ids left out because they couldn't be drawn. */
data class PushResult(val status: FrameStatus, val skipped: List<String>)

/** Uploads what the frame is missing, then hands it the playlist. */
object FrameSync {

    /**
     * Uploads every page the server lacks (in playlist order) and replaces the playlist.
     * Frames no longer in the playlist are pruned so the Pi's storage stays bounded.
     * [progress] receives (done, toUpload) after each page. Fails if no page at all could be drawn.
     */
    fun push(
        api: FrameApi,
        pages: List<FramePage>,
        intervalS: Int,
        shuffle: Boolean,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): PushResult {
        val unique = pages.distinctBy { it.id }
        val have = api.frames()
        val missing = unique.filter { it.id !in have }
        val skipped = mutableListOf<String>()
        progress(0, missing.size)
        missing.forEachIndexed { i, page ->
            val frame = page.render()
            if (frame == null) skipped += page.id else api.putFrame(page.id, frame)
            progress(i + 1, missing.size)
        }
        val playlist = unique.map { it.id } - skipped.toSet()
        if (playlist.isEmpty()) throw IOException("None of the pictures could be drawn")
        return PushResult(api.setPlaylist(playlist, intervalS, shuffle, prune = true), skipped)
    }

    /** Content-addressed id: identical frames share an id, so re-sending is free. */
    fun contentId(frame: ByteArray): String = hashId(frame)

    /** A stable id from a description of how a frame was made (source file, size, render options). */
    fun keyId(key: String): String = hashId(key.toByteArray(Charsets.UTF_8))

    private fun hashId(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).take(16).joinToString("") { "%02x".format(it) }
}
