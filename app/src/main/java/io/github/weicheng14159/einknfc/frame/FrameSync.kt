package io.github.weicheng14159.einknfc.frame

import java.security.MessageDigest

/** One frame of a playlist. [render] is only called when the server doesn't have [id] yet. */
class FramePage(val id: String, val render: () -> ByteArray)

/** Uploads what the frame is missing, then hands it the playlist. */
object FrameSync {

    /**
     * Uploads every page the server lacks (in playlist order) and replaces the playlist.
     * Frames no longer in the playlist are pruned so the Pi's storage stays bounded.
     * [progress] receives (uploaded, toUpload) after each upload.
     */
    fun push(
        api: FrameApi,
        pages: List<FramePage>,
        intervalS: Int,
        shuffle: Boolean,
        progress: (Int, Int) -> Unit = { _, _ -> },
    ): FrameStatus {
        val unique = pages.distinctBy { it.id }
        val have = api.frames()
        val missing = unique.filter { it.id !in have }
        progress(0, missing.size)
        missing.forEachIndexed { i, page ->
            api.putFrame(page.id, page.render())
            progress(i + 1, missing.size)
        }
        return api.setPlaylist(unique.map { it.id }, intervalS, shuffle, prune = true)
    }

    /** Content-addressed id: identical frames share an id, so re-sending is free. */
    fun contentId(frame: ByteArray): String = hashId(frame)

    /** A stable id from a description of how a frame was made (source file, size, render options). */
    fun keyId(key: String): String = hashId(key.toByteArray(Charsets.UTF_8))

    private fun hashId(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).take(16).joinToString("") { "%02x".format(it) }
}
